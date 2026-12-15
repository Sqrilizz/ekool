package eu.ekool.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class NativePatch {
    private static final String APP_VERSION = "7.6.8";
    private static final String API_BASE = "https://api-v2.ekool.eu";
    private static final String DEFAULT_TIMETABLE_URL = "https://laagna.tln.edu.ee/oppetoo/tunniplaan/";
    private static final String TIMETABLE_CLASS = "9B";
    private static final long FEED_CACHE_MS = 30000L;
    private static final long WEB_CACHE_DAY_MS = 24L * 60L * 60L * 1000L;
    private static final long WEB_CACHE_MONTH_MS = 30L * WEB_CACHE_DAY_MS;
    private static final String WEB_CACHE_UA = "Mozilla/5.0 (Linux; Android 16; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36";
    private static final Object WEB_CACHE_LOCKS_GUARD = new Object();
    private static final Map<String, Object> WEB_CACHE_LOCKS = new HashMap<String, Object>();
    private static android.content.Context appContext;
    private static final long MESSAGING_API_CACHE_MS = 30000L;
    private static final Object MESSAGING_API_LOCK = new Object();
    private static final Map<String, MessagingApiResponse> MESSAGING_API_CACHE = new HashMap<String, MessagingApiResponse>();
    private static final Map<String, MessagingFetchTask> MESSAGING_API_INFLIGHT = new HashMap<String, MessagingFetchTask>();
    private static String messagingTokenValue = "";
    private static final String[] MESSAGING_PREFETCH_PATHS = {
            "/users/me/settings",
            "/users/me",
            "/users/me/announcements",
            "/v2/conversations?page=1&search=&filter=&empty=true&forwarding=false"
    };
    private static JSONObject lastGradeCache;

    private static final class MessagingApiResponse {
        byte[] body;
        String mime;
        String encoding;
        int status;
        String reason;
        Map<String, String> headers;
        long fetchedAt;
    }

    private static final class MessagingFetchTask {
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        volatile MessagingApiResponse response;
    }

    private static String authHeader = "";
    private static String timetableUrl = DEFAULT_TIMETABLE_URL;
    private static String roleStudentId = "";
    private static String studentName = "Ученик";
    private static String studentSchool = "";

    private static final Object FEED_LOCK = new Object();
    private static final Object GRADE_LOCK = new Object();
    private static String feedRole = "";
    private static long feedAt = 0L;
    private static JSONArray feedItems;

    private static String semesterRole = "";
    private static long semesterAt = 0L;
    private static final Map<String, Object> semesterMap = new HashMap<String, Object>();
    private static JSONArray semesterData = new JSONArray();
    private static String currentSemesterId = "";
    private static String currentSemesterName = "";
    private static long currentSemesterStart = 0L;
    private static long currentSemesterEnd = 0L;
    private static volatile boolean gradeFilterCurrentTerm = true;
    private static volatile boolean finalGradesMode = false;

    private static String enrichedRole = "";
    private static long enrichedAt = 0L;
    private static JSONArray enrichedCache;

    private NativePatch() {
    }

    public static void install() {
        try {
            Class<?> provider = Class.forName("com.facebook.react.modules.network.OkHttpClientProvider");
            Class<?> factoryIface = Class.forName("com.facebook.react.modules.network.OkHttpClientFactory");
            Object factory = Proxy.newProxyInstance(factoryIface.getClassLoader(),
                    new Class<?>[]{factoryIface},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                            if ("createNewNetworkModuleClient".equals(method.getName())) {
                                return buildNativeClient();
                            }
                            return null;
                        }
                    });
            Method setter = provider.getMethod("setOkHttpClientFactory", factoryIface);
            setter.invoke(null, factory);
        } catch (Throwable error) {
            android.util.Log.e("MkoolNative", "install failed", error);
        }
    }

    private static Object buildNativeClient() throws Exception {
        Class<?> provider = Class.forName("com.facebook.react.modules.network.OkHttpClientProvider");
        Class<?> builderClass = Class.forName("L7.K");
        Class<?> clientClass = Class.forName("L7.L");
        Object builder = provider.getMethod("createClientBuilder").invoke(null);
        Object interceptor = createInterceptor();
        if (interceptor != null) {
            builderClass.getMethod("a", Class.forName("L7.E")).invoke(builder, interceptor);
        }
        java.lang.reflect.Constructor<?> ctor = clientClass.getConstructor(builderClass);
        return ctor.newInstance(builder);
    }

    private static Object createInterceptor() {
        try {
            final Class<?> interceptorClass = Class.forName("L7.E");
            return Proxy.newProxyInstance(interceptorClass.getClassLoader(),
                    new Class<?>[]{interceptorClass},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                            if (args != null && args.length == 1 && "intercept".equals(method.getName())) {
                                return interceptChain(args[0]);
                            }
                            return null;
                        }
                    });
        } catch (Throwable error) {
            android.util.Log.e("MkoolNative", "createInterceptor failed", error);
            return null;
        }
    }

    public static JSONObject fetchTimetableData() {
        return TimetableNative.fetchData(timetableUrl, TIMETABLE_CLASS);
    }

    static String reportStudentId() {
        return roleStudentId;
    }

    static String reportStudentName() {
        return studentName;
    }

    static String reportStudentSchool() {
        return studentSchool;
    }

    static JSONArray reportFeed() {
        return fetchFeedItems(roleStudentId, authHeader);
    }

    static JSONObject reportTimetable() {
        return TimetableNative.fetchData(timetableUrl, TIMETABLE_CLASS);
    }

    static JSONArray reportTasks(String startDate, String endDate) {
        try {
            JSONObject req = new JSONObject();
            req.put("version", APP_VERSION);
            String role = roleStudentId;
            if (role.length() == 0) {
                return new JSONArray();
            }
            Object result = upstreamJson(API_BASE + "/legacy/todolist/" + role + "/"
                    + startDate + "/" + endDate, "POST", authHeader, req);
            if (result instanceof JSONObject) {
                JSONArray list = ((JSONObject) result).optJSONArray("eventList");
                if (list != null) {
                    return list;
                }
            }
        } catch (Throwable ignored) {
        }
        return new JSONArray();
    }

    public static android.webkit.WebResourceResponse interceptWebRequest(
            android.webkit.WebView view, android.webkit.WebResourceRequest request) {
        try {
            if (request == null || request.getUrl() == null) {
                return null;
            }
            String url = request.getUrl().toString();
            android.webkit.WebResourceResponse api = interceptMessagingApi(
                    url, request.getMethod(), request.getRequestHeaders());
            if (api != null) {
                return api;
            }
            return interceptWebUrl(view, url);
        } catch (Throwable error) {
            android.util.Log.e("MkoolNative", "web intercept failed", error);
            return null;
        }
    }

    public static android.webkit.WebResourceResponse interceptWebRequest(
            android.webkit.WebView view, String url) {
        try {
            return interceptWebUrl(view, url);
        } catch (Throwable error) {
            android.util.Log.e("MkoolNative", "web intercept failed", error);
            return null;
        }
    }

    private static android.webkit.WebResourceResponse interceptWebUrl(
            android.webkit.WebView view, String url) {
        if (url == null || url.length() == 0) {
            return null;
        }
        android.net.Uri uri = android.net.Uri.parse(url);
        String host = uri.getHost();
        if (host == null) {
            return null;
        }
        host = host.toLowerCase();
        if (host.equals("weekly-reports.ekool.eu") || host.endsWith(".weekly-reports.ekool.eu")) {
            String html = WeeklyReportNative.buildHtml(uri.getPath());
            byte[] bytes;
            try {
                bytes = html.getBytes("UTF-8");
            } catch (Throwable ignored) {
                bytes = html.getBytes();
            }
            Map<String, String> headers = new HashMap<String, String>();
            headers.put("Cache-Control", "no-store");
            headers.put("Access-Control-Allow-Origin", "*");
            return new android.webkit.WebResourceResponse(
                    "text/html", "utf-8", 200, "OK", headers,
                    new java.io.ByteArrayInputStream(bytes));
        }
        if (isAnalyticsHost(host)) {
            return emptyAnalyticsResponse();
        }
        if ("messaging.ekool.eu".equals(host)) {
            maybeStartMessagingPrefetch(url);
        }
        return interceptStaticWebAsset(view, url);
    }

    private static boolean isAnalyticsHost(String host) {
        if (host == null) {
            return false;
        }
        return host.equals("www.googletagmanager.com")
                || host.equals("googletagmanager.com")
                || host.endsWith(".googletagmanager.com")
                || host.endsWith("google-analytics.com")
                || host.endsWith("doubleclick.net");
    }

    private static android.webkit.WebResourceResponse emptyAnalyticsResponse() {
        byte[] bytes;
        try {
            bytes = ("window.dataLayer=window.dataLayer||[];"
                    + "function gtag(){window.dataLayer.push(arguments);}").getBytes("UTF-8");
        } catch (Throwable ignored) {
            bytes = new byte[0];
        }
        Map<String, String> headers = new HashMap<String, String>();
        headers.put("Cache-Control", "public, max-age=86400");
        headers.put("Access-Control-Allow-Origin", "*");
        return new android.webkit.WebResourceResponse(
                "application/javascript", "utf-8", 200, "OK", headers,
                new java.io.ByteArrayInputStream(bytes));
    }

    private static void maybeStartMessagingPrefetch(String rawUrl) {
        try {
            if (rawUrl == null) {
                return;
            }
            Matcher matcher = Pattern.compile("[?&#]token2=([^&#]+)").matcher(rawUrl);
            if (!matcher.find()) {
                return;
            }
            String token = android.net.Uri.decode(matcher.group(1));
            if (token == null || token.length() < 10) {
                return;
            }
            String auth = "Bearer " + token;
            List<MessagingFetchTask> started = new ArrayList<MessagingFetchTask>();
            List<String> startedUrls = new ArrayList<String>();
            synchronized (MESSAGING_API_LOCK) {
                if (!token.equals(messagingTokenValue)) {
                    messagingTokenValue = token;
                    MESSAGING_API_CACHE.clear();
                }
                long now = System.currentTimeMillis();
                for (int i = 0; i < MESSAGING_PREFETCH_PATHS.length; i++) {
                    String url = "https://messaging-api.ekool.eu" + MESSAGING_PREFETCH_PATHS[i];
                    MessagingApiResponse cached = MESSAGING_API_CACHE.get(url);
                    if (cached != null && now - cached.fetchedAt < 5000L) {
                        continue;
                    }
                    if (MESSAGING_API_INFLIGHT.containsKey(url)) {
                        continue;
                    }
                    MessagingFetchTask task = new MessagingFetchTask();
                    MESSAGING_API_INFLIGHT.put(url, task);
                    started.add(task);
                    startedUrls.add(url);
                }
            }
            for (int i = 0; i < started.size(); i++) {
                startMessagingFetch(startedUrls.get(i), auth, started.get(i));
            }
        } catch (Throwable ignored) {
        }
    }

    private static void startMessagingFetch(final String url, final String auth,
                                            final MessagingFetchTask task) {
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                MessagingApiResponse response = null;
                try {
                    response = fetchMessagingGet(url, auth);
                } catch (Throwable ignored) {
                }
                synchronized (MESSAGING_API_LOCK) {
                    if (response != null && auth.equals("Bearer " + messagingTokenValue)) {
                        MESSAGING_API_CACHE.put(url, response);
                    }
                    if (MESSAGING_API_INFLIGHT.get(url) == task) {
                        MESSAGING_API_INFLIGHT.remove(url);
                    }
                }
                task.response = response;
                task.latch.countDown();
            }
        }, "MkoolMessagingFetch");
        thread.setDaemon(true);
        thread.start();
    }

    private static android.webkit.WebResourceResponse interceptMessagingApi(
            String url, String method, Map<String, String> requestHeaders) {
        try {
            if (url == null) {
                return null;
            }
            android.net.Uri uri = android.net.Uri.parse(url);
            String host = uri.getHost();
            if (host == null || !"messaging-api.ekool.eu".equalsIgnoreCase(host)) {
                return null;
            }
            if ("OPTIONS".equalsIgnoreCase(method)) {
                return messagingCorsPreflight();
            }
            if (!"GET".equalsIgnoreCase(method)) {
                return null;
            }
            String path = uri.getPath();
            if (path == null) {
                return null;
            }
            boolean cacheable = "/users/me".equals(path)
                    || "/users/me/settings".equals(path)
                    || "/users/me/announcements".equals(path)
                    || "/v2/conversations".equals(path);
            if (!cacheable) {
                return null;
            }
            String auth = null;
            if (requestHeaders != null) {
                for (Map.Entry<String, String> entry : requestHeaders.entrySet()) {
                    if (entry.getKey() != null && "authorization".equalsIgnoreCase(entry.getKey())) {
                        auth = entry.getValue();
                        break;
                    }
                }
            }
            if (auth == null || auth.length() == 0) {
                return null;
            }
            String key = url;
            MessagingFetchTask task = null;
            synchronized (MESSAGING_API_LOCK) {
                MessagingApiResponse cached = MESSAGING_API_CACHE.get(key);
                if (cached != null && System.currentTimeMillis() - cached.fetchedAt <= MESSAGING_API_CACHE_MS
                        && auth.equals("Bearer " + messagingTokenValue)) {
                    return messagingApiResponse(cached);
                }
                task = MESSAGING_API_INFLIGHT.get(key);
                if (task == null) {
                    task = new MessagingFetchTask();
                    MESSAGING_API_INFLIGHT.put(key, task);
                    startMessagingFetch(key, auth, task);
                }
            }
            task.latch.await(1500L, java.util.concurrent.TimeUnit.MILLISECONDS);
            MessagingApiResponse response = task.response;
            if (response != null) {
                return messagingApiResponse(response);
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static MessagingApiResponse fetchMessagingGet(String url, String auth) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection(java.net.Proxy.NO_PROXY);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(6000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("Authorization", auth);
            conn.setRequestProperty("Accept", "application/json, text/plain, */*");
            conn.setRequestProperty("Accept-Language", "et,en;q=0.9");
            conn.setRequestProperty("Origin", "https://messaging.ekool.eu");
            conn.setRequestProperty("Referer", "https://messaging.ekool.eu/");
            conn.setRequestProperty("User-Agent", WEB_CACHE_UA);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 400) {
                return null;
            }
            InputStream in = conn.getInputStream();
            java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
            try {
                byte[] chunk = new byte[16384];
                int count;
                while ((count = in.read(chunk)) > 0) {
                    buffer.write(chunk, 0, count);
                }
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
            MessagingApiResponse response = new MessagingApiResponse();
            response.body = buffer.toByteArray();
            response.status = code;
            response.reason = conn.getResponseMessage() == null ? "OK" : conn.getResponseMessage();
            String contentType = conn.getContentType();
            String mime = "application/json";
            String encoding = "utf-8";
            if (contentType != null) {
                String lower = contentType.toLowerCase(Locale.US);
                int semi = lower.indexOf(';');
                String m = (semi >= 0 ? lower.substring(0, semi) : lower).trim();
                if (m.length() > 0) {
                    mime = m;
                }
                int cs = lower.indexOf("charset=");
                if (cs >= 0) {
                    encoding = lower.substring(cs + 8).trim();
                    int end = encoding.indexOf(';');
                    if (end >= 0) {
                        encoding = encoding.substring(0, end).trim();
                    }
                    encoding = encoding.replace("\"", "");
                }
            }
            response.mime = mime;
            response.encoding = encoding;
            try {
                JSONObject parsedBody = new JSONObject(new String(response.body, "UTF-8"));
            } catch (Throwable parseError) {
            }
            Map<String, String> headers = new HashMap<String, String>();
            headers.put("Access-Control-Allow-Origin", "https://messaging.ekool.eu");
            headers.put("Access-Control-Allow-Credentials", "true");
            headers.put("Cache-Control", "no-store");
            headers.put("Content-Type", mime + (encoding == null ? "" : "; charset=" + encoding));
            headers.put("Content-Length", String.valueOf(response.body.length));
            response.headers = headers;
            response.fetchedAt = System.currentTimeMillis();
            return response;
        } catch (Throwable error) {
            return null;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static android.webkit.WebResourceResponse messagingApiResponse(MessagingApiResponse response) {
        return new android.webkit.WebResourceResponse(
                response.mime, response.encoding, response.status, response.reason,
                new HashMap<String, String>(response.headers),
                new java.io.ByteArrayInputStream(response.body));
    }

    private static android.webkit.WebResourceResponse messagingCorsPreflight() {
        Map<String, String> headers = new HashMap<String, String>();
        headers.put("Access-Control-Allow-Origin", "https://messaging.ekool.eu");
        headers.put("Access-Control-Allow-Credentials", "true");
        headers.put("Access-Control-Allow-Methods", "GET, POST, PUT, PATCH, DELETE, OPTIONS");
        headers.put("Access-Control-Allow-Headers", "Authorization, Content-Type, Accept, Accept-Language, X-Requested-With, X-Language");
        headers.put("Access-Control-Max-Age", "600");
        headers.put("Cache-Control", "no-store");
        headers.put("Content-Type", "text/plain; charset=utf-8");
        headers.put("Content-Length", "0");
        return new android.webkit.WebResourceResponse(
                "text/plain", "utf-8", 200, "OK", headers,
                new java.io.ByteArrayInputStream(new byte[0]));
    }

    static JSONObject latestGradeForNotification(String preferredId) {
        try {
            if (roleStudentId.length() > 0 && authHeader.length() > 0) {
                JSONObject payload = new JSONObject();
                payload.put("version", APP_VERSION);
                Object result = upstreamJson(API_BASE + "/legacy/feed/" + roleStudentId,
                        "POST", authHeader, payload, 6000);
                if (result instanceof JSONArray) {
                    JSONObject latest = pickLatestGrade((JSONArray) result, preferredId);
                    if (latest != null) {
                        saveLatestGrade(latest);
                        return latest;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return loadCachedLatestGrade();
    }

    private static JSONObject pickLatestGrade(JSONArray feed, String preferredId) {
        if (feed == null) {
            return null;
        }
        JSONObject best = null;
        long bestSeq = Long.MIN_VALUE;
        for (int i = 0; i < feed.length(); i++) {
            JSONObject item = feed.optJSONObject(i);
            if (item == null || item.optInt("itemType", -1) != 1) {
                continue;
            }
            String id = item.optString("id", "");
            if (preferredId != null && preferredId.length() > 0 && preferredId.equals(id)) {
                return item;
            }
            long seq = item.optLong("orderSeq", 0L);
            if (seq == 0L) {
                seq = item.optLong("createdTimestamp", 0L);
            }
            if (best == null || seq > bestSeq) {
                best = item;
                bestSeq = seq;
            }
        }
        return best;
    }

    private static void cacheLatestGradeFromFeed(JSONArray feed) {
        try {
            JSONObject latest = pickLatestGrade(feed, null);
            if (latest != null) {
                saveLatestGrade(latest);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void saveLatestGrade(JSONObject grade) {
        try {
            if (grade == null) {
                return;
            }
            lastGradeCache = new JSONObject(grade.toString());
            if (appContext == null) {
                return;
            }
            java.io.File file = new java.io.File(appContext.getFilesDir(), "mkool-latest-grade.json");
            OutputStream out = new java.io.FileOutputStream(file);
            try {
                out.write(grade.toString().getBytes("UTF-8"));
            } finally {
                out.close();
            }
        } catch (Throwable ignored) {
        }
    }

    private static JSONObject loadCachedLatestGrade() {
        try {
            if (lastGradeCache != null) {
                return new JSONObject(lastGradeCache.toString());
            }
            if (appContext == null) {
                return null;
            }
            java.io.File file = new java.io.File(appContext.getFilesDir(), "mkool-latest-grade.json");
            if (!file.exists()) {
                return null;
            }
            java.io.FileInputStream in = new java.io.FileInputStream(file);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            try {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            } finally {
                in.close();
            }
            JSONObject parsed = new JSONObject(out.toString("UTF-8"));
            lastGradeCache = parsed;
            return parsed;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void prefetchWebAssets(android.content.Context context) {
        if (context == null) {
            return;
        }
        appContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                prefetchMessagingAssets();
            }
        }, "MkoolWebPrefetch");
        thread.setDaemon(true);
        thread.start();
    }

    private static void prefetchMessagingAssets() {
        try {
            java.io.File dir = webCacheDirectory(appContext);
            if (dir == null) {
                return;
            }
            String htmlUrl = "https://messaging.ekool.eu/";
            ensurePrefetched(dir, htmlUrl);
            String html = readCachedText(dir, htmlUrl);
            if (html == null) {
                return;
            }
            List<String> queue = new ArrayList<String>();
            Matcher matcher = Pattern.compile("(?:src|href)\\s*=\\s*\"([^\"]+)\"").matcher(html);
            while (matcher.find()) {
                addPrefetchUrl(queue, htmlUrl, matcher.group(1));
            }
            int index = 0;
            while (index < queue.size() && index < 160) {
                String asset = queue.get(index++);
                ensurePrefetched(dir, asset);
                if (asset.contains(".css")) {
                    String css = readCachedText(dir, asset);
                    if (css != null) {
                        Matcher urls = Pattern.compile("url\\(\\s*['\"]?([^'\")]+)['\"]?\\s*\\)").matcher(css);
                        while (urls.find()) {
                            addPrefetchUrl(queue, asset, urls.group(1));
                        }
                    }
                } else if (asset.contains(".js")) {
                    String js = readCachedText(dir, asset);
                    if (js != null) {
                        Matcher rel = Pattern.compile("\"\\./([A-Za-z0-9_.-]+\\.(?:js|css))\"").matcher(js);
                        while (rel.find()) {
                            addPrefetchUrl(queue, asset, "./" + rel.group(1));
                        }
                        Matcher mapped = Pattern.compile("\"(assets/[A-Za-z0-9_.-]+\\.(?:js|css))\"").matcher(js);
                        while (mapped.find()) {
                            addPrefetchUrl(queue, "https://messaging.ekool.eu/", mapped.group(1));
                            addPrefetchUrl(queue, "https://web-assets.ekool.eu/messaging-frontend/", mapped.group(1));
                        }
                    }
                }
            }
            for (int i = 0; i < queue.size(); i++) {
                String envUrl = queue.get(i);
                if (envUrl.contains("/config/env.js")) {
                    String env = readCachedText(dir, envUrl);
                    if (env != null) {
                        Matcher cdn = Pattern.compile("\"VITE_FRONTEND_TOLGEE_CDN\":\"([^\"]+)\"").matcher(env);
                        if (cdn.find()) {
                            String base = cdn.group(1);
                            String[] spaces = {"monorepo", "error-toasts"};
                            String[] locales = {"et", "en", "ru"};
                            for (int s = 0; s < spaces.length; s++) {
                                for (int l = 0; l < locales.length; l++) {
                                    ensurePrefetched(dir, base + "/" + spaces[s] + "/" + locales[l] + ".json");
                                }
                            }
                        }
                    }
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void addPrefetchUrl(List<String> queue, String baseUrl, String ref) {
        try {
            if (ref == null) {
                return;
            }
            String value = ref.trim();
            if (value.length() == 0 || value.startsWith("data:") || value.startsWith("#")
                    || value.startsWith("javascript:")) {
                return;
            }
            String abs = new URL(new URL(baseUrl), value).toString();
            int hash = abs.indexOf('#');
            if (hash >= 0) {
                abs = abs.substring(0, hash);
            }
            if (staticAssetTtl(abs) <= 0) {
                return;
            }
            if (!queue.contains(abs)) {
                queue.add(abs);
            }
        } catch (Throwable ignored) {
        }
    }

    private static long staticAssetTtl(String url) {
        try {
            URL parsed = new URL(url);
            String host = parsed.getHost();
            if (host == null) {
                return -1L;
            }
            host = host.toLowerCase(Locale.US);
            String path = parsed.getPath();
            if (path == null) {
                path = "";
            }
            if ("messaging.ekool.eu".equals(host)) {
                if (path.length() == 0 || "/".equals(path) || "/index.html".equals(path)) {
                    return WEB_CACHE_DAY_MS;
                }
                if (path.startsWith("/config/") && path.endsWith(".js")) {
                    return WEB_CACHE_DAY_MS;
                }
                if (path.startsWith("/assets/")) {
                    return WEB_CACHE_MONTH_MS;
                }
                return -1L;
            }
            if ("web-assets.ekool.eu".equals(host) && path.startsWith("/messaging-frontend/assets/")) {
                return WEB_CACHE_MONTH_MS;
            }
            if ("tolgee-translations.ekool.eu".equals(host) && path.startsWith("/translations/")) {
                return WEB_CACHE_MONTH_MS;
            }
            if ("files.ekool.eu".equals(host)) {
                if (path.startsWith("/favicons/")) {
                    return WEB_CACHE_MONTH_MS;
                }
                if (path.startsWith("/ekool-files/profiles/")) {
                    return WEB_CACHE_DAY_MS;
                }
                return -1L;
            }
            if (host.endsWith("unpkg.com") && path.contains("@simplewebauthn/")) {
                return WEB_CACHE_MONTH_MS;
            }
            if ("fonts.googleapis.com".equals(host) && path.startsWith("/css")) {
                return WEB_CACHE_DAY_MS;
            }
            if ("fonts.gstatic.com".equals(host)) {
                return WEB_CACHE_MONTH_MS;
            }
            if (host.endsWith("jsdelivr.net") && path.contains("@mdi/font")) {
                return WEB_CACHE_DAY_MS;
            }
        } catch (Throwable ignored) {
        }
        return -1L;
    }

    private static android.webkit.WebResourceResponse interceptStaticWebAsset(
            android.webkit.WebView view, String url) {
        String cleanUrl = url;
        int hash = cleanUrl.indexOf('#');
        if (hash >= 0) {
            cleanUrl = cleanUrl.substring(0, hash);
        }
        long ttl = staticAssetTtl(cleanUrl);
        if (ttl <= 0) {
            return null;
        }
        android.content.Context context = view != null ? view.getContext() : null;
        if (context == null) {
            context = appContext;
        }
        java.io.File dir = webCacheDirectory(context);
        if (dir == null) {
            return null;
        }
        String key = webCacheKey(cleanUrl);
        Object lock = webCacheLock(key);
        synchronized (lock) {
            android.webkit.WebResourceResponse cached = serveCachedWebAsset(dir, key, ttl);
            if (cached != null) {
                return cached;
            }
            return fetchAndCacheWebAsset(dir, key, cleanUrl, ttl);
        }
    }

    private static void ensurePrefetched(java.io.File dir, String url) {
        if (dir == null || url == null) {
            return;
        }
        long ttl = staticAssetTtl(url);
        if (ttl <= 0) {
            return;
        }
        String key = webCacheKey(url);
        Object lock = webCacheLock(key);
        synchronized (lock) {
            if (isCachedWebAssetFresh(dir, key, ttl)) {
                return;
            }
            android.webkit.WebResourceResponse response = fetchAndCacheWebAsset(dir, key, url, ttl);
            if (response != null) {
                try {
                    if (response.getData() != null) {
                        response.getData().close();
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static java.io.File webCacheDirectory(android.content.Context context) {
        if (context == null) {
            return null;
        }
        try {
            java.io.File dir = new java.io.File(context.getCacheDir(), "mkool-web");
            if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
                return null;
            }
            return dir;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String webCacheKey(String url) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(url.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < bytes.length; i++) {
                int value = bytes[i] & 0xFF;
                if (value < 16) {
                    sb.append('0');
                }
                sb.append(Integer.toHexString(value));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return Integer.toHexString(url.hashCode());
        }
    }

    private static Object webCacheLock(String key) {
        synchronized (WEB_CACHE_LOCKS_GUARD) {
            Object lock = WEB_CACHE_LOCKS.get(key);
            if (lock == null) {
                lock = new Object();
                WEB_CACHE_LOCKS.put(key, lock);
            }
            return lock;
        }
    }

    private static boolean isCachedWebAssetFresh(java.io.File dir, String key, long ttl) {
        java.io.File data = new java.io.File(dir, key + ".bin");
        java.io.File meta = new java.io.File(dir, key + ".txt");
        if (!data.exists() || !meta.exists() || data.length() <= 0) {
            return false;
        }
        long age = System.currentTimeMillis() - data.lastModified();
        return age >= -1000L && age <= ttl;
    }

    private static android.webkit.WebResourceResponse serveCachedWebAsset(
            java.io.File dir, String key, long ttl) {
        if (!isCachedWebAssetFresh(dir, key, ttl)) {
            return null;
        }
        java.io.File data = new java.io.File(dir, key + ".bin");
        java.io.File meta = new java.io.File(dir, key + ".txt");
        try {
            String mime = "application/octet-stream";
            String encoding = null;
            BufferedReader reader = new BufferedReader(new InputStreamReader(
                    new java.io.FileInputStream(meta), "UTF-8"));
            try {
                String mimeLine = reader.readLine();
                String encLine = reader.readLine();
                if (mimeLine != null && mimeLine.trim().length() > 0) {
                    mime = mimeLine.trim();
                }
                if (encLine != null && encLine.trim().length() > 0) {
                    encoding = encLine.trim();
                }
            } finally {
                reader.close();
            }
            Map<String, String> headers = new HashMap<String, String>();
            headers.put("Cache-Control", "public, max-age=" + (ttl / 1000L));
            headers.put("Access-Control-Allow-Origin", "*");
            headers.put("Content-Length", String.valueOf(data.length()));
            return new android.webkit.WebResourceResponse(
                    mime, encoding, 200, "OK", headers,
                    new java.io.FileInputStream(data));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static android.webkit.WebResourceResponse fetchAndCacheWebAsset(
            java.io.File dir, String key, String url, long ttl) {
        HttpURLConnection conn = null;
        java.io.File tmpData = new java.io.File(dir, key + ".tmp");
        java.io.File tmpMeta = new java.io.File(dir, key + ".tmpmeta");
        try {
            conn = (HttpURLConnection) new URL(url).openConnection(java.net.Proxy.NO_PROXY);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", WEB_CACHE_UA);
            conn.setRequestProperty("Accept-Encoding", "gzip");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                return null;
            }
            String contentType = conn.getContentType();
            String mime = "application/octet-stream";
            String encoding = null;
            if (contentType != null) {
                String lower = contentType.toLowerCase(Locale.US);
                int semi = lower.indexOf(';');
                String m = (semi >= 0 ? lower.substring(0, semi) : lower).trim();
                if (m.length() > 0) {
                    mime = m;
                }
                int cs = lower.indexOf("charset=");
                if (cs >= 0) {
                    encoding = lower.substring(cs + 8).trim();
                    int end = encoding.indexOf(';');
                    if (end >= 0) {
                        encoding = encoding.substring(0, end).trim();
                    }
                    encoding = encoding.replace("\"", "");
                }
            }
            if (encoding == null && (mime.startsWith("text/") || mime.contains("javascript")
                    || mime.contains("json") || mime.contains("svg"))) {
                encoding = "utf-8";
            }
            InputStream in = conn.getInputStream();
            String encodingHeader = conn.getContentEncoding();
            if (encodingHeader != null && encodingHeader.toLowerCase(Locale.US).contains("gzip")) {
                in = new java.util.zip.GZIPInputStream(in);
            }
            OutputStream out = new java.io.FileOutputStream(tmpData);
            try {
                byte[] buffer = new byte[32768];
                int count;
                while ((count = in.read(buffer)) > 0) {
                    out.write(buffer, 0, count);
                }
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
                out.close();
            }
            tmpData.setLastModified(System.currentTimeMillis());
            OutputStream metaOut = new java.io.FileOutputStream(tmpMeta);
            try {
                metaOut.write((mime + "\n" + (encoding == null ? "" : encoding)).getBytes("UTF-8"));
            } finally {
                metaOut.close();
            }
            java.io.File data = new java.io.File(dir, key + ".bin");
            java.io.File meta = new java.io.File(dir, key + ".txt");
            if (tmpData.renameTo(data)) {
                if (!tmpMeta.renameTo(meta)) {
                    tmpMeta.delete();
                }
                return serveCachedWebAsset(dir, key, ttl);
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
            if (tmpData.exists()) {
                tmpData.delete();
            }
            if (tmpMeta.exists()) {
                tmpMeta.delete();
            }
        }
    }

    private static String readCachedText(java.io.File dir, String url) {
        try {
            long ttl = staticAssetTtl(url);
            if (ttl <= 0) {
                return null;
            }
            String key = webCacheKey(url);
            if (!isCachedWebAssetFresh(dir, key, ttl)) {
                return null;
            }
            java.io.File data = new java.io.File(dir, key + ".bin");
            java.io.FileInputStream in = new java.io.FileInputStream(data);
            try {
                byte[] bytes = new byte[(int) Math.min(data.length(), 4096L * 1024L)];
                int offset = 0;
                int read;
                while (offset < bytes.length && (read = in.read(bytes, offset, bytes.length - offset)) > 0) {
                    offset += read;
                }
                return new String(bytes, 0, offset, "UTF-8");
            } finally {
                in.close();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object interceptChain(Object chain) throws Throwable {
        Class<?> requestClass = Class.forName("L7.O");
        Object request = getField(chain, "e");
        if (request == null) {
            return call(chain, "b", new Class<?>[]{requestClass}, request);
        }
        URL url = null;
        String method = "";
        String auth = "";
        try {
            Object httpUrl = getField(request, "a");
            url = (URL) call(httpUrl, "k", new Class<?>[0]);
            method = String.valueOf(getField(request, "b"));
            Object headers = getField(request, "c");
            auth = header(headers, "Authorization");
            if (auth == null || auth.length() == 0) {
                auth = header(headers, "authorization");
            }
        } catch (Throwable ignored) {
        }
        String host = url == null ? "" : url.getHost();
        String path = url == null ? "" : url.getPath();
        if ("api-v2.ekool.eu".equals(host) && auth != null && auth.length() > 0) {
            authHeader = auth;
        }
        if (roleStudentId.length() == 0 && path != null) {
            Matcher studentMatcher = Pattern.compile(
                    "^/legacy/(?:feed|gradesheet|absences90Days|timetable|lessons|todolist)/(\\d+)").matcher(path);
            if (studentMatcher.find()) {
                roleStudentId = studentMatcher.group(1);
            }
        }
        Object response = call(chain, "b", new Class<?>[]{requestClass}, request);
        if ("api-v2.ekool.eu".equals(host) && "GET".equals(method) && path != null
                && path.matches("^/students/\\d+/semesters$")) {
            try {
                String body = readBody(response);
                JSONObject payload = new JSONObject(body);
                JSONArray data = payload.optJSONArray("data");
                if (data != null) {
                    payload.put("data", sortedSemesters(data));
                    return buildResponse(response, payload.toString(), 200, "OK",
                            "application/json; charset=utf-8");
                }
            } catch (Throwable ignored) {
            }
            return response;
        }
        if (!"api-v2.ekool.eu".equals(host) || !"POST".equals(method)) {
            return response;
        }
        String useAuth = auth != null && auth.length() > 0 ? auth : authHeader;
        try {
            if ("/legacy/person".equals(path)) {
                String body = readBody(response);
                JSONObject payload = new JSONObject(body);
                int changed = patchPerson(payload);
                if (changed > 0) {
                    return buildResponse(response, payload.toString(), 200, "OK",
                            "application/json; charset=utf-8");
                }
                return buildResponse(response, body, getIntField(response, "d"),
                        String.valueOf(getField(response, "c")), "application/json; charset=utf-8");
            }
            Matcher subjects = Pattern.compile("^/legacy/gradesheet/(\\d+)$").matcher(path);
            if (subjects.matches()) {
                String role = subjects.group(1);
                JSONArray grades = enrichGrades(role, useAuth);
                JSONArray subjectsList = buildSubjects(grades);
                JSONObject out = new JSONObject();
                out.put("subjectsList", subjectsList);
                return buildResponse(response, out.toString(), 200, "OK",
                        "application/json; charset=utf-8");
            }
            Matcher consolidated = Pattern.compile("^/legacy/gradesheet/(\\d+)/consolidated/([^/]+)$").matcher(path);
            if (consolidated.matches()) {
                String role = consolidated.group(1);
                String journalId = consolidated.group(2);
                JSONArray grades = enrichGrades(role, useAuth);
                JSONArray selected = new JSONArray();
                for (int i = 0; i < grades.length(); i++) {
                    JSONObject grade = grades.optJSONObject(i);
                    if (grade == null) {
                        continue;
                    }
                    if (journalId.equals(grade.optString("subjectId", ""))
                            || journalId.equals(grade.optString("journalId", ""))) {
                        selected.put(grade);
                        if (grade.optInt("gradeTypeId", -1) == 2) {
                        }
                    }
                }
                return buildResponse(response, filterForPaevikGrades(selected).toString(), 200, "OK",
                        "application/json; charset=utf-8");
            }
            Matcher gradePath = Pattern.compile("^/legacy/grades/(\\d+)/(\\d+)$").matcher(path);
            if (gradePath.matches()) {
                String role = gradePath.group(1);
                String gradeId = gradePath.group(2);
                JSONObject payload = buildGradeDetails(role, gradeId, useAuth);
                return buildResponse(response, payload.toString(), 200, "OK",
                        "application/json; charset=utf-8");
            }
            Matcher absences = Pattern.compile("^/legacy/absences90Days/(\\d+)$").matcher(path);
            if (absences.matches()) {
                JSONArray entries = buildAbsenceEntries(absences.group(1), useAuth);
                return buildResponse(response, entries.toString(), 200, "OK",
                        "application/json; charset=utf-8");
            }
            Matcher absenceDetails = Pattern.compile("^/legacy/lessonEventByAbsence/(\\d+)/([^/]+)$").matcher(path);
            if (absenceDetails.matches()) {
                JSONObject payload = buildAbsenceDetails(absenceDetails.group(1), absenceDetails.group(2), useAuth);
                return buildResponse(response, payload.toString(), 200, "OK",
                        "application/json; charset=utf-8");
            }
            Matcher timetable = Pattern.compile("^/legacy/timetable/(\\d+)/(\\d{2}\\.\\d{2}\\.\\d{4})/(\\d{2}\\.\\d{2}\\.\\d{4})$").matcher(path);
            if (timetable.matches()) {
                JSONObject payload = buildTimetable(timetable.group(2), timetable.group(3));
                if (payload != null) {
                    return buildResponse(response, payload.toString(), 200, "OK",
                            "application/json; charset=utf-8");
                }
            }
        } catch (Throwable error) {
            android.util.Log.e("MkoolNative", "intercept failed " + path, error);
        }
        return response;
    }

    private static String header(Object headers, String name) {
        try {
            Object value = call(headers, "b", new Class<?>[]{String.class}, name);
            return value instanceof String ? (String) value : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String readBody(Object response) throws Exception {
        Object body = getField(response, "g");
        if (body == null) {
            return "";
        }
        return String.valueOf(call(body, "string", new Class<?>[0]));
    }

    private static Object buildResponse(Object original, String body, int code, String message,
                                        String contentType) throws Exception {
        Object builder = call(original, "v", new Class<?>[0]);
        Object headersBuilder = getField(builder, "f");
        call(headersBuilder, "g", new Class<?>[]{String.class}, "Content-Length");
        call(headersBuilder, "h", new Class<?>[]{String.class, String.class}, "Content-Type", contentType);
        setIntField(builder, "c", code);
        setField(builder, "d", message);
        Class<?> mediaTypeClass = Class.forName("L7.G");
        Object mediaType = callStatic(Class.forName("L7.F"), "a",
                new Class<?>[]{String.class}, contentType);
        Object responseBody = callStatic(Class.forName("L7.Z"), "create",
                new Class<?>[]{String.class, mediaTypeClass}, body, mediaType);
        setField(builder, "g", responseBody);
        return call(builder, "a", new Class<?>[0]);
    }

    private static Object getField(Object target, String name) throws Exception {
        Field field = target.getClass().getField(name);
        return field.get(target);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getField(name);
        field.set(target, value);
    }

    private static int getIntField(Object target, String name) throws Exception {
        Field field = target.getClass().getField(name);
        return field.getInt(target);
    }

    private static void setIntField(Object target, String name, int value) throws Exception {
        Field field = target.getClass().getField(name);
        field.setInt(target, value);
    }

    private static Object call(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = target.getClass().getMethod(name, types);
        return method.invoke(target, args);
    }

    private static Object callStatic(Class<?> cls, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = cls.getMethod(name, types);
        return method.invoke(null, args);
    }

    private static int patchPerson(JSONObject payload) {
        int[] changed = {0};
        patchPersonNode(payload, changed);
        return changed[0];
    }

    private static void patchPersonNode(Object node, int[] changed) {
        if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            Object rolesObj = obj.opt("roles");
            if (rolesObj instanceof JSONArray) {
                JSONArray roles = (JSONArray) rolesObj;
                for (int i = 0; i < roles.length(); i++) {
                    JSONObject role = roles.optJSONObject(i);
                    if (role == null) {
                        continue;
                    }
                    String sid = role.optString("studentId", "");
                    if (sid.length() > 0) {
                        boolean matches = roleStudentId.length() == 0 || roleStudentId.equals(sid);
                        if (roleStudentId.length() == 0) {
                            roleStudentId = sid;
                        }
                        if (matches) {
                            String first = role.optString("firstName", "");
                            String last = role.optString("lastName", "");
                            String full = (first + " " + last).trim();
                            if (full.length() > 0) {
                                studentName = full;
                            }
                            String school = role.optString("schoolName", "");
                            if (school.length() > 0) {
                                studentSchool = school;
                            }
                        }
                    }
                    if (!role.optBoolean("mKoolActivated", false)) {
                        try {
                            role.put("mKoolActivated", true);
                            changed[0]++;
                        } catch (Throwable ignored) {
                        }
                    }
                    String url = role.optString("timetableUrl", "");
                    if (url.length() > 0 && !url.startsWith("http://127.0.0.1")) {
                        timetableUrl = url;
                    }
                }
            }
            if (obj.has("premium") && !obj.optBoolean("premium", true)) {
                try {
                    obj.put("premium", true);
                    changed[0]++;
                } catch (Throwable ignored) {
                }
            }
            Object adData = obj.opt("adData");
            if (adData instanceof JSONObject) {
                JSONObject ad = (JSONObject) adData;
                Object hasPremium = ad.opt("hasPremium");
                if (hasPremium instanceof JSONArray) {
                    try {
                        JSONArray arr = new JSONArray();
                        arr.put("true");
                        ad.put("hasPremium", arr);
                        changed[0]++;
                    } catch (Throwable ignored) {
                    }
                }
            }
            java.util.Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                Object value = obj.opt(key);
                if (value instanceof JSONObject || value instanceof JSONArray) {
                    patchPersonNode(value, changed);
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                Object value = arr.opt(i);
                if (value instanceof JSONObject || value instanceof JSONArray) {
                    patchPersonNode(value, changed);
                }
            }
        }
    }

    private static Object upstreamJson(String url, String method, String auth, JSONObject payload) {
        return upstreamJson(url, method, auth, payload, 25000);
    }

    private static Object upstreamJson(String url, String method, String auth, JSONObject payload, int timeoutMs) {
        HttpURLConnection conn = null;
        BufferedReader reader = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection(java.net.Proxy.NO_PROXY);
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestMethod(method);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "okhttp/4.12.1");
            if (auth != null && auth.length() > 0) {
                conn.setRequestProperty("Authorization", auth);
            }
            if (payload != null) {
                byte[] data = payload.toString().getBytes("UTF-8");
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setFixedLengthStreamingMode(data.length);
                OutputStream out = conn.getOutputStream();
                out.write(data);
                out.close();
            }
            int code = conn.getResponseCode();
            InputStream stream = code >= 200 && code < 400
                    ? conn.getInputStream() : conn.getErrorStream();
            if (stream == null) {
                return null;
            }
            reader = new BufferedReader(new InputStreamReader(stream, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
            String text = sb.toString().trim();
            if (text.startsWith("[")) {
                return new JSONArray(text);
            }
            return new JSONObject(text);
        } catch (Throwable ignored) {
            return null;
        } finally {
            try {
                if (reader != null) {
                    reader.close();
                }
            } catch (Throwable ignored) {
            }
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static JSONArray fetchFeedItems(String roleId, String auth) {
        long now = System.currentTimeMillis();
        synchronized (FEED_LOCK) {
            if (roleId != null && roleId.equals(feedRole) && feedItems != null
                    && now - feedAt < FEED_CACHE_MS) {
                return feedItems;
            }
            try {
                JSONObject payload = new JSONObject();
                payload.put("version", APP_VERSION);
                Object result = upstreamJson(API_BASE + "/legacy/feed/" + roleId, "POST", auth, payload);
                if (result instanceof JSONArray) {
                    feedRole = roleId;
                    feedAt = now;
                    feedItems = (JSONArray) result;
                    cacheLatestGradeFromFeed(feedItems);
                    return feedItems;
                }
                if (roleId != null && roleId.equals(feedRole) && feedItems != null) {
                    return feedItems;
                }
            } catch (Throwable ignored) {
            }
            return new JSONArray();
        }
    }

    static void setGradeFilterCurrentTerm(boolean enabled) {
        gradeFilterCurrentTerm = enabled;
    }

    static boolean isGradeFilterCurrentTerm() {
        return gradeFilterCurrentTerm;
    }

    static String gradeFilterLabel() {
        return gradeFilterCurrentTerm ? "Этот триместр" : "Все оценки";
    }

    static boolean setFinalGradesMode(boolean enabled) {
        if (finalGradesMode == enabled) {
            return false;
        }
        finalGradesMode = enabled;
        return true;
    }

    private static void loadSemesters(String roleId, String auth) {
        long now = System.currentTimeMillis();
        synchronized (FEED_LOCK) {
            if (roleId != null && roleId.equals(semesterRole) && now - semesterAt < FEED_CACHE_MS) {
                return;
            }
            Map<String, Object> loaded = new HashMap<String, Object>();
            JSONArray sorted = new JSONArray();
            boolean success = false;
            try {
                Object result = upstreamJson(API_BASE + "/students/" + roleId + "/semesters", "GET", auth, null);
                if (result instanceof JSONObject) {
                    success = true;
                    JSONArray rawData = ((JSONObject) result).optJSONArray("data");
                    sorted = sortedSemesters(rawData);
                    for (int i = 0; i < sorted.length(); i++) {
                        JSONObject semester = sorted.optJSONObject(i);
                        if (semester == null) {
                            continue;
                        }
                        String name = semester.optString("name", "");
                        if (name.length() > 0 && semester.has("id") && !semester.isNull("id")) {
                            loaded.put(name, semester.opt("id"));
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            if (success) {
                semesterMap.clear();
                semesterMap.putAll(loaded);
                semesterData = sorted;
                updateCurrentSemester(sorted, now);
                semesterRole = roleId;
                semesterAt = now;
            }
        }
    }

    private static JSONArray sortedSemesters(JSONArray data) {
        JSONArray sorted = new JSONArray();
        if (data == null) {
            return sorted;
        }
        List<JSONObject> list = new ArrayList<JSONObject>();
        for (int i = 0; i < data.length(); i++) {
            JSONObject semester = data.optJSONObject(i);
            if (semester != null) {
                list.add(semester);
            }
        }
        java.util.Collections.sort(list, new Comparator<JSONObject>() {
            @Override
            public int compare(JSONObject a, JSONObject b) {
                return a.optString("start_date", "").compareTo(b.optString("start_date", ""));
            }
        });
        for (int i = 0; i < list.size(); i++) {
            sorted.put(list.get(i));
        }
        return sorted;
    }

    private static long parseIsoDay(String value, boolean endOfDay) {
        if (value == null || value.length() < 10) {
            return 0L;
        }
        try {
            java.text.SimpleDateFormat format = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US);
            format.setLenient(false);
            java.util.Date date = format.parse(value.substring(0, 10));
            if (date == null) {
                return 0L;
            }
            long ms = date.getTime();
            return endOfDay ? ms + 86399999L : ms;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static void updateCurrentSemester(JSONArray semesters, long now) {
        currentSemesterId = "";
        currentSemesterName = "";
        currentSemesterStart = 0L;
        currentSemesterEnd = 0L;
        if (semesters == null || semesters.length() == 0) {
            return;
        }
        JSONObject fallback = null;
        JSONObject active = null;
        for (int i = 0; i < semesters.length(); i++) {
            JSONObject semester = semesters.optJSONObject(i);
            if (semester == null) {
                continue;
            }
            long start = parseIsoDay(semester.optString("start_date", ""), false);
            long end = parseIsoDay(semester.optString("end_date", ""), true);
            if (start <= 0L) {
                continue;
            }
            if (start <= now) {
                fallback = semester;
            }
            if (now >= start && (end <= 0L || now <= end)) {
                active = semester;
                break;
            }
        }
        JSONObject chosen = active != null ? active : fallback;
        if (chosen == null) {
            return;
        }
        currentSemesterId = chosen.has("id") && !chosen.isNull("id") ? String.valueOf(chosen.opt("id")) : "";
        currentSemesterName = chosen.optString("name", "");
        currentSemesterStart = parseIsoDay(chosen.optString("start_date", ""), false);
        currentSemesterEnd = parseIsoDay(chosen.optString("end_date", ""), true);
    }

    private static long gradeTimeMs(JSONObject grade) {
        try {
            long seq = grade.optLong("orderSeq", 0L);
            if (seq > 100000000000L) {
                return seq;
            }
            long created = grade.optLong("createdTimestamp", 0L);
            if (created > 100000000000L) {
                return created;
            }
            if (created > 1000000000L) {
                return created * 1000L;
            }
            String[] fields = {"lastModified", "createdDateTime", "createdDate", "lessonDate"};
            String[] patterns = {"dd.MM.yyyy HH:mm", "dd.MM.yyyy HH:mm:ss", "dd.MM.yyyy"};
            for (int f = 0; f < fields.length; f++) {
                String value = grade.optString(fields[f], "");
                if (value == null || value.length() < 8 || "null".equals(value)) {
                    continue;
                }
                for (int p = 0; p < patterns.length; p++) {
                    try {
                        java.text.SimpleDateFormat format = new java.text.SimpleDateFormat(patterns[p], Locale.US);
                        format.setLenient(false);
                        java.util.Date date = format.parse(value);
                        if (date != null) {
                            return date.getTime();
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return 0L;
    }

    private static JSONArray filterForPaevikGrades(JSONArray grades) {
        if (finalGradesMode || !gradeFilterCurrentTerm) {
            return grades;
        }
        if (grades == null || (currentSemesterName.length() == 0 && currentSemesterId.length() == 0)) {
            return grades;
        }
        JSONArray out = new JSONArray();
        for (int i = 0; i < grades.length(); i++) {
            JSONObject grade = grades.optJSONObject(i);
            if (grade == null) {
                continue;
            }
            int type = grade.optInt("gradeTypeId", -1);
            if (type != 1 && type != 5) {
                continue;
            }
            if (grade.has("termId") && !grade.isNull("termId")) {
                if (currentSemesterId.length() > 0
                        && currentSemesterId.equals(String.valueOf(grade.opt("termId")))) {
                    out.put(grade);
                }
                continue;
            }
            String termName = grade.optString("termName", "");
            if (termName.length() > 0 && !"null".equalsIgnoreCase(termName)) {
                if (termName.equalsIgnoreCase(currentSemesterName)) {
                    out.put(grade);
                }
                continue;
            }
            long time = gradeTimeMs(grade);
            if (time <= 0L) {
                out.put(grade);
                continue;
            }
            if (currentSemesterStart <= 0L
                    || (time >= currentSemesterStart
                    && (currentSemesterEnd <= 0L || time <= currentSemesterEnd))) {
                out.put(grade);
            }
        }
        return out;
    }

    private static JSONArray enrichGrades(String roleId, String auth) {
        long now = System.currentTimeMillis();
        synchronized (GRADE_LOCK) {
            if (roleId != null && roleId.equals(enrichedRole) && enrichedCache != null
                    && now - enrichedAt < FEED_CACHE_MS && enrichedAt >= feedAt) {
                return enrichedCache;
            }
            JSONArray rawItems = fetchFeedItems(roleId, auth);
            loadSemesters(roleId, auth);
            JSONArray result = buildEnrichedGrades(rawItems);
            enrichedRole = roleId;
            enrichedAt = System.currentTimeMillis();
            enrichedCache = result;
            return result;
        }
    }

    private static JSONArray buildEnrichedGrades(JSONArray rawItems) {
        JSONArray result = new JSONArray();
        int index = 0;
        for (int i = 0; i < rawItems.length(); i++) {
            JSONObject raw = rawItems.optJSONObject(i);
            if (raw == null || raw.optInt("itemType", -1) != 1) {
                continue;
            }
            try {
                JSONObject item = new JSONObject(raw.toString());
                String subjectName = item.optString("subjectName", "");
                if (subjectName.length() == 0) {
                    subjectName = "Muu";
                }
                item.put("subjectName", subjectName);
                if (!item.has("subjectId") || item.isNull("subjectId")) {
                    long subjectId = 900000000L + (Math.abs(subjectName.hashCode()) % 100000L) + index;
                    item.put("subjectId", subjectId);
                }
                String termName = item.optString("termName", "");
                if ((!item.has("termId") || item.isNull("termId"))
                        && termName.length() > 0 && semesterMap.containsKey(termName)) {
                    item.put("termId", semesterMap.get(termName));
                }
                String created = item.optString("createdDate", "");
                if (created.length() == 0 || "null".equals(created)) {
                    String fallback = item.optString("lastModified", "");
                    if (fallback.length() == 0) {
                        fallback = item.optString("lessonDate", "");
                    }
                    if (fallback.length() > 0) {
                        item.put("createdDate", fallback);
                    }
                }
                String createdDt = item.optString("createdDateTime", "");
                if (createdDt.length() == 0 || "null".equals(createdDt)) {
                    String fallback = item.optString("lastModified", "");
                    if (fallback.length() == 0) {
                        fallback = item.optString("lessonDate", "");
                    }
                    if (fallback.length() > 0) {
                        item.put("createdDateTime", fallback);
                    }
                }
                result.put(item);
                index++;
            } catch (Throwable ignored) {
            }
        }
        return result;
    }

    private static JSONArray buildSubjects(JSONArray grades) {
        Map<String, JSONObject> subjects = new LinkedHashMap<String, JSONObject>();
        for (int i = 0; i < grades.length(); i++) {
            JSONObject grade = grades.optJSONObject(i);
            if (grade == null) {
                continue;
            }
            String subjectId = grade.optString("subjectId", "");
            String subjectName = grade.optString("subjectName", "Muu");
            String key = subjectId + "|" + subjectName;
            if (!subjects.containsKey(key)) {
                try {
                    JSONObject subject = new JSONObject();
                    subject.put("subjectId", grade.opt("subjectId"));
                    subject.put("subjectName", subjectName);
                    JSONArray courses = new JSONArray();
                    JSONObject course = new JSONObject();
                    course.put("journalId", grade.opt("subjectId"));
                    course.put("id", grade.opt("subjectId"));
                    course.put("name", subjectName);
                    course.put("courseName", subjectName);
                    courses.put(course);
                    subject.put("courses", courses);
                    subjects.put(key, subject);
                } catch (Throwable ignored) {
                }
            }
        }
        JSONArray result = new JSONArray();
        for (JSONObject subject : subjects.values()) {
            result.put(subject);
        }
        return result;
    }

    private static JSONObject buildGradeDetails(String roleId, String gradeId, String auth) {
        JSONArray grades = enrichGrades(roleId, auth);
        JSONObject found = null;
        for (int i = 0; i < grades.length(); i++) {
            JSONObject grade = grades.optJSONObject(i);
            if (grade != null && gradeId.equals(grade.optString("id", ""))) {
                found = grade;
                break;
            }
        }
        JSONObject payload;
        try {
            payload = found != null ? new JSONObject(found.toString()) : new JSONObject();
            if (found == null) {
                payload.put("id", gradeId);
                payload.put("subjectName", "Muu");
            }
        } catch (Throwable ignored) {
            payload = new JSONObject();
        }
        try {
            JSONObject req = new JSONObject();
            req.put("version", APP_VERSION);
            req.put("itemType", 1);
            Object details = upstreamJson(API_BASE + "/legacy/feeditem/" + roleId + "/" + gradeId,
                    "POST", auth, req);
            if (details instanceof JSONObject) {
                JSONObject detailsObj = (JSONObject) details;
                JSONObject dbGrade = detailsObj.optJSONObject("dbGrade");
                if (dbGrade != null) {
                    java.util.Iterator<String> keys = dbGrade.keys();
                    while (keys.hasNext()) {
                        String key = keys.next();
                        Object value = dbGrade.opt(key);
                        if (value != null && value != JSONObject.NULL) {
                            payload.put(key, value);
                        }
                    }
                    if (found != null && found.optString("lastModified", "").length() > 0) {
                        payload.put("lastModified", found.optString("lastModified"));
                    }
                }
                payload.put("previousEvents", detailsObj.opt("previousEvents") != null
                        ? detailsObj.opt("previousEvents") : new JSONArray());
                payload.put("statistics", detailsObj.has("statistics")
                        ? detailsObj.opt("statistics") : JSONObject.NULL);
            }
        } catch (Throwable ignored) {
        }
        return payload;
    }

    private static String parseShortDate(String value) {
        if (value == null) {
            return "";
        }
        Matcher matcher = Pattern.compile("^(\\d{2})\\.(\\d{2})\\.(\\d{4})").matcher(value);
        if (!matcher.find()) {
            return "";
        }
        return matcher.group(1) + "." + matcher.group(2) + "." + matcher.group(3);
    }

    private static long parseShortDateUtc(String value) {
        if (value == null) {
            return 0L;
        }
        Matcher matcher = Pattern.compile("^(\\d{2})\\.(\\d{2})\\.(\\d{4})").matcher(value);
        if (!matcher.find()) {
            return 0L;
        }
        try {
            Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
            cal.set(Integer.parseInt(matcher.group(3)),
                    Integer.parseInt(matcher.group(2)) - 1,
                    Integer.parseInt(matcher.group(1)), 12, 0, 0);
            cal.set(Calendar.MILLISECOND, 0);
            return cal.getTimeInMillis();
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static final class AbsenceEntry {
        JSONObject json;
        double orderSeq;
    }

    private static List<AbsenceEntry> collectAbsences(String roleId, String auth) {
        JSONArray feed = fetchFeedItems(roleId, auth);
        Map<String, AbsenceEntry> notes = new LinkedHashMap<String, AbsenceEntry>();
        for (int i = 0; i < feed.length(); i++) {
            JSONObject item = feed.optJSONObject(i);
            if (item == null || item.optInt("itemType", -1) != 6) {
                continue;
            }
            String noteId = item.optString("id", "");
            if (noteId.length() == 0) {
                continue;
            }
            double seq = 0.0;
            if (item.has("orderSeq") && !item.isNull("orderSeq")) {
                seq = item.optDouble("orderSeq", 0.0);
            }
            AbsenceEntry existing = notes.get(noteId);
            if (existing != null && existing.orderSeq > seq) {
                continue;
            }
            try {
                AbsenceEntry entry = new AbsenceEntry();
                entry.json = new JSONObject(item.toString());
                entry.orderSeq = seq;
                notes.put(noteId, entry);
            } catch (Throwable ignored) {
            }
        }
        List<AbsenceEntry> entries = new ArrayList<AbsenceEntry>();
        for (Map.Entry<String, AbsenceEntry> mapEntry : notes.entrySet()) {
            String noteId = mapEntry.getKey();
            JSONObject note = mapEntry.getValue().json;
            try {
                String reason = note.optString("textContent", "").trim();
                if (reason.length() == 0) {
                    reason = "Отсутствие";
                }
                String author = note.optString("authorName", "");
                String startText = note.optString("startDate", "");
                if (startText.length() == 0) {
                    startText = note.optString("lastModified", "");
                }
                String endText = note.optString("endDate", "");
                if (endText.length() == 0) {
                    endText = startText;
                }
                String startDate = parseShortDate(startText);
                String endDate = parseShortDate(endText);
                double orderSeq = mapEntry.getValue().orderSeq;
                if (orderSeq <= 0.0) {
                    long anchor = parseShortDateUtc(startText);
                    if (anchor == 0L) {
                        anchor = System.currentTimeMillis();
                    }
                    orderSeq = anchor;
                }
                long numericId;
                try {
                    numericId = Long.parseLong(noteId);
                } catch (Throwable ignored) {
                    numericId = Math.abs((long) noteId.hashCode()) % 1000000000L;
                }
                JSONObject entry = new JSONObject();
                entry.put("id", numericId);
                entry.put("orderSeq", orderSeq);
                entry.put("createdTimestamp", JSONObject.NULL);
                entry.put("subjectName", reason);
                entry.put("reason", reason);
                entry.put("teacherName", author);
                entry.put("authorName", author);
                JSONObject details = new JSONObject();
                details.put("teacherName", author);
                details.put("reason", reason);
                entry.put("details", details);
                entry.put("status", note.has("status") ? note.opt("status") : 1);
                entry.put("startDate", startDate.length() > 0 ? startDate : startText);
                entry.put("endDate", endDate.length() > 0 ? endDate : endText);
                entry.put("textContent", reason);
                AbsenceEntry result = new AbsenceEntry();
                result.json = entry;
                result.orderSeq = orderSeq;
                entries.add(result);
            } catch (Throwable ignored) {
            }
        }
        Collections.sort(entries, new Comparator<AbsenceEntry>() {
            @Override
            public int compare(AbsenceEntry a, AbsenceEntry b) {
                return Double.compare(b.orderSeq, a.orderSeq);
            }
        });
        return entries;
    }

    private static JSONArray buildAbsenceEntries(String roleId, String auth) {
        JSONArray out = new JSONArray();
        for (AbsenceEntry entry : collectAbsences(roleId, auth)) {
            out.put(entry.json);
        }
        return out;
    }

    private static JSONObject buildAbsenceDetails(String roleId, String absenceId, String auth) {
        try {
            for (AbsenceEntry entry : collectAbsences(roleId, auth)) {
                if (absenceId.equals(entry.json.optString("id", ""))) {
                    JSONObject payload = new JSONObject(entry.json.toString());
                    if (payload.optString("subjectName", "").length() == 0) {
                        payload.put("subjectName", "Отсутствие");
                    }
                    if (payload.optString("authorName", "").length() == 0) {
                        payload.put("authorName", payload.optString("teacherName", ""));
                    }
                    if (payload.optString("textContent", "").length() == 0) {
                        payload.put("textContent", payload.optString("reason", ""));
                    }
                    return payload;
                }
            }
            JSONObject payload = new JSONObject();
            payload.put("id", absenceId);
            payload.put("subjectName", "Отсутствие");
            payload.put("reason", "");
            payload.put("teacherName", "");
            payload.put("authorName", "");
            payload.put("status", 1);
            payload.put("textContent", "");
            return payload;
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    private static JSONObject buildTimetable(String startText, String endText) {
        try {
            JSONObject data = TimetableNative.fetchData(timetableUrl, TIMETABLE_CLASS);
            if (!data.optBoolean("ok", false)) {
                return null;
            }
            JSONArray events = buildScheduleEvents(data, startText, endText);
            if (events == null) {
                return null;
            }
            JSONObject out = new JSONObject();
            out.put("eventList", events);
            out.put("weekNo", isoWeek(startText));
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int isoWeek(String startText) {
        Matcher matcher = Pattern.compile("^(\\d{2})\\.(\\d{2})\\.(\\d{4})$").matcher(startText);
        if (!matcher.matches()) {
            return 1;
        }
        try {
            Calendar cal = Calendar.getInstance(Locale.US);
            cal.setFirstDayOfWeek(Calendar.MONDAY);
            cal.setMinimalDaysInFirstWeek(4);
            cal.set(Integer.parseInt(matcher.group(3)),
                    Integer.parseInt(matcher.group(2)) - 1,
                    Integer.parseInt(matcher.group(1)));
            return cal.get(Calendar.WEEK_OF_YEAR);
        } catch (Throwable ignored) {
            return 1;
        }
    }

    private static JSONArray buildScheduleEvents(JSONObject data, String startText, String endText) {
        Matcher startMatcher = Pattern.compile("^(\\d{2})\\.(\\d{2})\\.(\\d{4})$").matcher(startText);
        Matcher endMatcher = Pattern.compile("^(\\d{2})\\.(\\d{2})\\.(\\d{4})$").matcher(endText);
        if (!startMatcher.matches() || !endMatcher.matches()) {
            return null;
        }
        int sy = Integer.parseInt(startMatcher.group(3));
        int sm = Integer.parseInt(startMatcher.group(2)) - 1;
        int sd = Integer.parseInt(startMatcher.group(1));
        int ey = Integer.parseInt(endMatcher.group(3));
        int em = Integer.parseInt(endMatcher.group(2)) - 1;
        int ed = Integer.parseInt(endMatcher.group(1));
        JSONArray days = data.optJSONArray("days");
        JSONArray lessons = data.optJSONArray("lessons");
        JSONArray cells = data.optJSONArray("cells");
        if (lessons == null) {
            lessons = new JSONArray();
        }
        if (cells == null) {
            cells = new JSONArray();
        }
        Integer classLevel = null;
        Matcher classMatcher = Pattern.compile("\\d+").matcher(data.optString("className", ""));
        if (classMatcher.find()) {
            try {
                classLevel = Integer.parseInt(classMatcher.group(0));
            } catch (Throwable ignored) {
                classLevel = null;
            }
        }
        JSONArray events = new JSONArray();
        Calendar current = Calendar.getInstance();
        current.set(sy, sm, sd, 0, 0, 0);
        current.set(Calendar.MILLISECOND, 0);
        Calendar end = Calendar.getInstance();
        end.set(ey, em, ed, 0, 0, 0);
        end.set(Calendar.MILLISECOND, 0);
        Pattern timePattern = Pattern.compile("^\\s*(\\d{1,2}):(\\d{2})\\s*-\\s*(\\d{1,2}):(\\d{2})\\s*$");
        while (!current.after(end)) {
            int weekday = (current.get(Calendar.DAY_OF_WEEK) + 5) % 7;
            if (days == null || weekday >= days.length()) {
                current.add(Calendar.DAY_OF_MONTH, 1);
                continue;
            }
            Calendar utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
            utc.set(current.get(Calendar.YEAR), current.get(Calendar.MONTH), current.get(Calendar.DAY_OF_MONTH), 0, 0, 0);
            utc.set(Calendar.MILLISECOND, 0);
            long timestamp = utc.getTimeInMillis();
            String dateKey = String.format(Locale.US, "%04d%02d%02d",
                    current.get(Calendar.YEAR), current.get(Calendar.MONTH) + 1, current.get(Calendar.DAY_OF_MONTH));
            for (int ci = 0; ci < cells.length(); ci++) {
                JSONObject cell = cells.optJSONObject(ci);
                if (cell == null || cell.optInt("day", -1) != weekday) {
                    continue;
                }
                JSONArray entries = cell.optJSONArray("entries");
                if (entries == null || entries.length() == 0) {
                    continue;
                }
                int span = Math.max(1, cell.optInt("span", 1));
                int startLesson = cell.optInt("lesson", 0);
                for (int offset = 0; offset < span; offset++) {
                    int lessonIndex = startLesson + offset;
                    if (lessonIndex < 0 || lessonIndex >= lessons.length()) {
                        continue;
                    }
                    JSONObject lesson = lessons.optJSONObject(lessonIndex);
                    String time = lesson == null ? "" : lesson.optString("time", "");
                    Matcher timeMatcher = timePattern.matcher(time);
                    if (!timeMatcher.matches()) {
                        continue;
                    }
                    int lessonNumber = lessonIndex + 1;
                    for (int ei = 0; ei < entries.length(); ei++) {
                        JSONObject entry = entries.optJSONObject(ei);
                        if (entry == null) {
                            continue;
                        }
                        try {
                            long eventId = Long.parseLong("88" + dateKey
                                    + String.format(Locale.US, "%02d", lessonNumber) + ei);
                            JSONObject event = new JSONObject();
                            event.put("id", eventId);
                            event.put("name", entry.optString("subject", ""));
                            event.put("teacher", entry.optString("teacher", ""));
                            event.put("room", entry.optString("room", ""));
                            event.put("beginHour", timeMatcher.group(1));
                            event.put("beginHourMinutes", timeMatcher.group(2));
                            event.put("endHour", timeMatcher.group(3));
                            event.put("endHourMinutes", timeMatcher.group(4));
                            event.put("date", weekday + 1);
                            event.put("lessonNumber", lessonNumber);
                            event.put("parallelName", JSONObject.NULL);
                            event.put("classLevel", classLevel != null ? classLevel : JSONObject.NULL);
                            event.put("timestamp", timestamp);
                            events.put(event);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
            current.add(Calendar.DAY_OF_MONTH, 1);
        }
        return events;
    }
}
