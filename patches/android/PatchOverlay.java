package eu.ekool.app;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class PatchOverlay implements Application.ActivityLifecycleCallbacks {
    private static final Set<String> GRADE_LABELS = new HashSet<String>(Arrays.asList(
            "Ülesande hinne", "Kontrolltöö hinne", "Tunnihinne", "Perioodihinne",
            "Eksamihinne", "Aastahinne", "Aastaeksami hinne", "Kooliastme hinne",
            "Оценка за задание", "Контрольная работа", "Оценка за урок", "Оценка за триместр"
    ));
    private static final Set<String> SUMMARY_GRADE_LABELS = new HashSet<String>(Arrays.asList(
            "Perioodihinne", "Eksamihinne", "Aastahinne", "Aastaeksami hinne", "Kooliastme hinne",
            "Оценка за триместр", "Экзамен", "Годовая", "Экзамен за триместр", "Годовая оценка"
    ));
    private static final int[] TARGET_ORDER = {5, 4, 3, 2};
    private static final String TIMETABLE_URL = "https://laagna.tln.edu.ee/oppetoo/tunniplaan/";
    private static final String TIMETABLE_CLASS = "9B";
    private static final String TIMETABLE_ENDPOINT = "http://127.0.0.1:8787/api/external-timetable";
    private static PatchOverlay instance;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Activity currentActivity;
    private TextView button;
    private View bannerView;
    private String bannerKey = "";
    private String lastGrades = "";
    private Dialog activeDialog;
    private FrameLayout timetableOverlay;
    private JSONObject timetableData;
    private String timetableError = "";
    private boolean timetableLoading = false;
    private long timetableLoadedAt = 0L;
    private int timetableDay = -1;
    private View watchedDecor;
    private android.view.ViewTreeObserver.OnGlobalLayoutListener layoutListener;
    private boolean refreshing = false;
    private boolean layoutRefreshPosted = false;
    private long suppressLayoutUntil = 0L;
    private String lastBottomTab = "";
    private final List<Object[]> topScanCandidates = new ArrayList<Object[]>();
    private String bottomTabScan = "";
    private TextView watchedTitleView;
    private String watchedTitleText = "";
    private android.webkit.WebView watchedWebView;
    private String watchedWebUrl = "";
    private TextView watchedTimetableTabView;
    private boolean watchedTimetableActive = false;
    private TextView topScanView;
    private TextView scannedTimetableTab;
    private boolean scannedTimetableActive = false;

    private final Runnable layoutRefresh = new Runnable() {
        @Override
        public void run() {
            layoutRefreshPosted = false;
            try {
                refresh();
            } catch (Throwable ignored) {
            }
        }
    };

    private final Runnable quickCheck = new Runnable() {
        @Override
        public void run() {
            try {
                checkWatchedState();
            } catch (Throwable ignored) {
            }
            handler.postDelayed(this, 40L);
        }
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            try {
                refresh();
            } catch (Throwable ignored) {
            }
            handler.postDelayed(this, 1200L);
        }
    };

    public static void install(Application app) {
        if (instance != null) {
            return;
        }
        try {
            NativePatch.install();
        } catch (Throwable ignored) {
        }
        try {
            NativePatch.prefetchWebAssets(app);
        } catch (Throwable ignored) {
        }
        try {
            instance = new PatchOverlay();
            app.registerActivityLifecycleCallbacks(instance);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onActivityResumed(Activity activity) {
        currentActivity = activity;
        applyHighRefresh(activity);
        attachLayoutWatcher(activity);
        handler.removeCallbacks(tick);
        handler.removeCallbacks(layoutRefresh);
        handler.removeCallbacks(quickCheck);
        layoutRefreshPosted = false;
        handler.postDelayed(tick, 1200L);
        handler.postDelayed(quickCheck, 30L);
        scheduleLayoutRefresh(150L);
    }

    private void checkWatchedState() {
        Activity activity = currentActivity;
        if (activity == null || activity.isFinishing()) {
            return;
        }
        boolean needRefresh = false;
        if (watchedTitleView != null) {
            if (!watchedTitleView.isAttachedToWindow() || !watchedTitleView.isShown()) {
                needRefresh = true;
            } else {
                CharSequence cs = watchedTitleView.getText();
                String value = cs == null ? "" : cs.toString().trim();
                if (!value.equals(watchedTitleText)) {
                    needRefresh = true;
                }
            }
        } else if (watchedWebView != null) {
            String url = watchedWebView.getUrl();
            if (url == null) {
                url = "";
            }
            if (!watchedWebView.isShown() || !url.equals(watchedWebUrl)) {
                needRefresh = true;
            }
        }
        if (!needRefresh && watchedTimetableTabView != null) {
            if (!watchedTimetableTabView.isAttachedToWindow() || !watchedTimetableTabView.isShown()) {
                needRefresh = true;
            } else {
                boolean activeNow = isTabTextViewActive(watchedTimetableTabView);
                if (activeNow != watchedTimetableActive) {
                    needRefresh = true;
                }
            }
        }
        if (needRefresh) {
            scheduleLayoutRefresh(0L);
        }
    }

    private void attachLayoutWatcher(Activity activity) {
        detachLayoutWatcher();
        try {
            View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
            if (decor == null) {
                return;
            }
            watchedDecor = decor;
            layoutListener = new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                @Override
                public void onGlobalLayout() {
                    if (android.os.SystemClock.uptimeMillis() < suppressLayoutUntil) {
                        return;
                    }
                    scheduleLayoutRefresh(70L);
                }
            };
            decor.getViewTreeObserver().addOnGlobalLayoutListener(layoutListener);
        } catch (Throwable ignored) {
        }
    }

    private void detachLayoutWatcher() {
        try {
            if (watchedDecor != null && layoutListener != null) {
                android.view.ViewTreeObserver observer = watchedDecor.getViewTreeObserver();
                if (observer != null && observer.isAlive()) {
                    observer.removeOnGlobalLayoutListener(layoutListener);
                }
            }
        } catch (Throwable ignored) {
        }
        watchedDecor = null;
        layoutListener = null;
    }

    private void scheduleLayoutRefresh(long delayMs) {
        if (layoutRefreshPosted) {
            return;
        }
        layoutRefreshPosted = true;
        handler.postDelayed(layoutRefresh, delayMs);
    }

    private void applyHighRefresh(Activity activity) {
        try {
            Window window = activity.getWindow();
            if (window == null) {
                return;
            }
            float targetFps = 120f;
            int bestModeId = 0;
            Display display = window.getWindowManager().getDefaultDisplay();
            if (display != null) {
                Display.Mode[] modes = display.getSupportedModes();
                Display.Mode best = null;
                if (modes != null) {
                    for (Display.Mode mode : modes) {
                        if (best == null || mode.getRefreshRate() > best.getRefreshRate()) {
                            best = mode;
                        }
                    }
                }
                if (best != null) {
                    targetFps = best.getRefreshRate();
                    bestModeId = best.getModeId();
                }
            }
            WindowManager.LayoutParams attrs = window.getAttributes();
            attrs.preferredRefreshRate = targetFps;
            if (bestModeId != 0) {
                attrs.preferredDisplayModeId = bestModeId;
            }
            window.setAttributes(attrs);
            if (Build.VERSION.SDK_INT >= 35) {
                View decor = window.getDecorView();
                if (decor != null) {
                    decor.setRequestedFrameRate(targetFps);
                }
            }
            try {
                java.lang.reflect.Method method = Window.class.getMethod(
                        "setFrameRate", float.class, int.class);
                method.invoke(window, targetFps, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onActivityPaused(Activity activity) {
        if (activity == currentActivity) {
            handler.removeCallbacks(tick);
            handler.removeCallbacks(layoutRefresh);
            handler.removeCallbacks(quickCheck);
            layoutRefreshPosted = false;
            detachLayoutWatcher();
            dismissCalculator();
            removeBanner();
            removeButton();
            removeTimetableOverlay();
            currentActivity = null;
        }
    }

    @Override
    public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
    }

    @Override
    public void onActivityStarted(Activity activity) {
    }

    @Override
    public void onActivityStopped(Activity activity) {
    }

    @Override
    public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
    }

    @Override
    public void onActivityDestroyed(Activity activity) {
        if (activity == currentActivity) {
            dismissCalculator();
            currentActivity = null;
        }
    }

    private int dp(float value) {
        Activity activity = currentActivity;
        if (activity == null) {
            return Math.round(value);
        }
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, activity.getResources().getDisplayMetrics()));
    }

    private void removeButton() {
        if (button != null && button.getParent() instanceof ViewGroup) {
            ((ViewGroup) button.getParent()).removeView(button);
        }
        button = null;
    }

    private void removeBanner() {
        if (bannerView != null && bannerView.getParent() instanceof ViewGroup) {
            ((ViewGroup) bannerView.getParent()).removeView(bannerView);
        }
        bannerView = null;
        bannerKey = "";
    }

    private void removeTimetableOverlay() {
        if (timetableOverlay != null && timetableOverlay.getParent() instanceof ViewGroup) {
            ((ViewGroup) timetableOverlay.getParent()).removeView(timetableOverlay);
        }
        timetableOverlay = null;
    }

    private void hideTimetableOverlay() {
        if (timetableOverlay != null && timetableOverlay.getVisibility() != View.GONE) {
            timetableOverlay.setVisibility(View.GONE);
        }
    }

    private void hideBanner() {
        if (bannerView != null && bannerView.getVisibility() != View.GONE) {
            bannerView.setVisibility(View.GONE);
        }
    }

    private void refresh() {
        if (refreshing) {
            return;
        }
        refreshing = true;
        try {
            refreshInternal();
        } finally {
            refreshing = false;
            suppressLayoutUntil = android.os.SystemClock.uptimeMillis() + 100L;
        }
    }

    private void refreshInternal() {
        Activity activity = currentActivity;
        if (activity == null || activity.isFinishing()) {
            return;
        }
        View rootView = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
        if (!(rootView instanceof ViewGroup)) {
            return;
        }
        ViewGroup decor = (ViewGroup) rootView;
        List<String> texts = new ArrayList<String>();
        collectTexts(decor, texts, 400);
        boolean subjectScreen = isSubjectScreen(texts);
        if (subjectScreen) {
            lastGrades = extractGrades(texts);
            if (button == null) {
                button = createButton(activity);
                decor.addView(button);
            }
            if (button.getVisibility() != View.VISIBLE) {
                button.setVisibility(View.VISIBLE);
            }
        } else if (button != null && button.getVisibility() != View.GONE) {
            button.setVisibility(View.GONE);
        }

        String topTitle = findTopTitle(activity, decor, texts);
        watchedTitleView = topScanView;
        watchedTitleText = topTitle;
        int mode;
        if (topTitle.length() > 0) {
            watchedWebView = null;
            watchedWebUrl = "";
            if ("Konto".equals(topTitle)) {
                lastBottomTab = "Konto";
                watchedTimetableTabView = null;
                watchedTimetableActive = false;
                hideBanner();
                hideTimetableOverlay();
                bannerKey = "";
                return;
            }
            if ("Kodu".equals(topTitle) || "Kalender".equals(topTitle)) {
                lastBottomTab = topTitle;
            } else if ("Kõik hinded".equals(topTitle) || "Päevik".equals(topTitle)) {
                lastBottomTab = "Päevik";
            }
            mode = isMainTitle(topTitle) ? 1 : 2;
        } else {
            watchedTitleView = null;
            watchedTitleText = "";
            watchedWebView = null;
            watchedWebUrl = "";
            watchedTimetableTabView = null;
            watchedTimetableActive = false;
            String activeTab = findActiveBottomTab(activity, decor);
            if (activeTab.length() == 0) {
                activeTab = lastBottomTab;
            }
            if ("Vestlused".equals(activeTab)) {
                android.webkit.WebView web = findWebView(decor);
                if (web != null) {
                    String url = web.getUrl();
                    if (url == null) {
                        url = "";
                    }
                    watchedWebView = web;
                    watchedWebUrl = url;
                    lastBottomTab = "Vestlused";
                    if (url.contains("weekly-reports.ekool.eu")) {
                        topTitle = "Nädalaraport";
                        mode = 2;
                    } else if (url.contains("#/main")) {
                        topTitle = "Vestlused";
                        mode = 2;
                    } else {
                        topTitle = "Vestlused";
                        mode = 1;
                    }
                } else {
                    mode = 1;
                }
            } else if ("Konto".equals(activeTab)) {
                hideBanner();
                hideTimetableOverlay();
                bannerKey = "";
                return;
            } else {
                // A detail screen without a visible header title (e.g. grade details):
                // keep the previous header instead of falling back to another tab.
                hideTimetableOverlay();
                if (bannerView == null || bannerKey.length() == 0) {
                    hideBanner();
                    return;
                }
                if (bannerView.getVisibility() != View.VISIBLE) {
                    bannerView.setVisibility(View.VISIBLE);
                }
                return;
            }
        }
        try {
            if ("Lõplikud hinded".equals(topTitle)) {
                if (NativePatch.setFinalGradesMode(true)) {
                    bounceTabsForGradeRefresh(activity);
                }
            } else if ("Kõik hinded".equals(topTitle) || "Päevik".equals(topTitle)) {
                if (NativePatch.setFinalGradesMode(false)) {
                    bounceTabsForGradeRefresh(activity);
                }
            }
        } catch (Throwable ignored) {
        }
        String title = topTitle;
        if (title.length() == 0) {
            hideBanner();
            hideTimetableOverlay();
            return;
        }
        String key = mode + "|" + title;
        if (bannerView == null || !key.equals(bannerKey)) {
            removeBanner();
            bannerView = createBanner(activity, title, mode);
            FrameLayout.LayoutParams bannerParams = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(60));
            bannerParams.gravity = Gravity.TOP;
            bannerParams.topMargin = statusBarHeight(activity);
            decor.addView(bannerView, bannerParams);
            bannerKey = key;
        }
        if (bannerView.getVisibility() != View.VISIBLE) {
            bannerView.setVisibility(View.VISIBLE);
        }
        boolean showTimetable = "Kalender".equals(topTitle) && isTimetableTabActive(activity, decor);
        watchedTimetableTabView = "Kalender".equals(topTitle) ? scannedTimetableTab : null;
        watchedTimetableActive = showTimetable;
        updateTimetableOverlay(activity, decor, showTimetable);
    }

    private void dispatchBack(Activity activity) {
        try {
            java.lang.reflect.Method getDispatcher = activity.getClass()
                    .getMethod("getOnBackPressedDispatcher");
            Object dispatcher = getDispatcher.invoke(activity);
            if (dispatcher != null) {
                java.lang.reflect.Method onBack = dispatcher.getClass().getMethod("onBackPressed");
                onBack.invoke(dispatcher);
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            activity.onBackPressed();
        } catch (Throwable ignored) {
        }
    }

    private boolean isMainTitle(String title) {
        return "Kodu".equals(title) || "Kalender".equals(title) || "Vestlused".equals(title)
                || "Päevik".equals(title) || "Kõik hinded".equals(title);
    }

    private android.webkit.WebView findWebView(View view) {
        if (view == null || view == bannerView || view == button) {
            return null;
        }
        if (view instanceof android.webkit.WebView && isEffectivelyVisible(view)) {
            return (android.webkit.WebView) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                android.webkit.WebView found = findWebView(group.getChildAt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private String topScanBest = "";

    private boolean isEffectivelyVisible(View view) {
        if (view == null) {
            return false;
        }
        View current = view;
        for (int depth = 0; depth < 40 && current != null; depth++) {
            if (current.getVisibility() != View.VISIBLE) {
                return false;
            }
            if (current.getAlpha() <= 0.01f) {
                return false;
            }
            if (current.getScaleX() <= 0.01f || current.getScaleY() <= 0.01f) {
                return false;
            }
            android.view.ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return view.getWidth() > 0 && view.getHeight() > 0;
    }

    private String findTopTitle(Activity activity, ViewGroup decor, List<String> fallbackTexts) {
        int statusBar = statusBarHeight(activity);
        int maxTop = statusBar + dp(60);
        int maxLeft = Math.round(activity.getResources().getDisplayMetrics().widthPixels * 0.65f);
        topScanCandidates.clear();
        topScanBest = "";
        topScanView = null;
        try {
            scanTopTitleView(decor, 0, 0, statusBar, maxTop, maxLeft);
        } catch (Throwable ignored) {
        }
        if (topScanCandidates.isEmpty()) {
            return "";
        }
        Object[] best = null;
        int bestY = Integer.MAX_VALUE;
        int bestX = Integer.MAX_VALUE;
        for (Object[] candidate : topScanCandidates) {
            int x = (Integer) candidate[2];
            int y = (Integer) candidate[3];
            if (y < bestY || (y == bestY && x < bestX)) {
                bestY = y;
                bestX = x;
                best = candidate;
            }
        }
        if (best != null) {
            topScanBest = (String) best[1];
            topScanView = (TextView) best[0];
        }
        return topScanBest == null ? "" : topScanBest;
    }

    private void scanTopTitleView(View view, int baseX, int baseY, int statusBar, int maxTop, int maxLeft) {
        if (view == null || view == bannerView || view == button || view == timetableOverlay) {
            return;
        }
        int width = view.getWidth();
        int height = view.getHeight();
        if (width <= 0 || height <= 0) {
            return;
        }
        int x = baseX + view.getLeft() + Math.round(view.getTranslationX());
        int y = baseY + view.getTop() + Math.round(view.getTranslationY());
        if (y > maxTop || y + height < statusBar) {
            return;
        }
        if (view instanceof TextView && isEffectivelyVisible(view)) {
            CharSequence cs = ((TextView) view).getText();
            float textSize = ((TextView) view).getTextSize();
            if (cs != null && textSize >= dp(15)) {
                String value = cs.toString().trim();
                boolean valid = value.length() >= 2 && value.length() <= 40
                        && !value.matches("^[0-9 /.,:–\\-]+$")
                        && !GRADE_LABELS.contains(value)
                        && !value.startsWith("Vaata")
                        && !"M".equals(value);
                if (valid && y >= statusBar + dp(10) && y <= maxTop && x >= 0 && x <= maxLeft) {
                    topScanCandidates.add(new Object[]{view, value, x, y});
                }
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            int childBaseX = x - group.getScrollX();
            int childBaseY = y - group.getScrollY();
            for (int i = 0; i < group.getChildCount(); i++) {
                scanTopTitleView(group.getChildAt(i), childBaseX, childBaseY, statusBar, maxTop, maxLeft);
            }
        }
    }

    private boolean isBottomTabName(String value) {
        return "Kodu".equals(value) || "Kalender".equals(value) || "Vestlused".equals(value)
                || "Päevik".equals(value) || "Konto".equals(value);
    }

    private String findActiveBottomTab(Activity activity, ViewGroup decor) {
        bottomTabScan = "";
        int minY = activity.getResources().getDisplayMetrics().heightPixels - dp(120);
        try {
            scanBottomTabs(decor, 0, 0, minY);
        } catch (Throwable ignored) {
        }
        return bottomTabScan == null ? "" : bottomTabScan;
    }

    private void scanBottomTabs(View view, int baseX, int baseY, int minY) {
        if (view == null || view == bannerView || view == button || view == timetableOverlay) {
            return;
        }
        int width = view.getWidth();
        int height = view.getHeight();
        if (width <= 0 || height <= 0) {
            return;
        }
        int x = baseX + view.getLeft() + Math.round(view.getTranslationX());
        int y = baseY + view.getTop() + Math.round(view.getTranslationY());
        if (y + height < minY) {
            return;
        }
        if (view instanceof TextView && isEffectivelyVisible(view)) {
            CharSequence cs = ((TextView) view).getText();
            if (cs != null) {
                String value = cs.toString().trim();
                if (isBottomTabName(value) && y >= minY && isViewSelected(view)) {
                    bottomTabScan = value;
                }
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            int childBaseX = x - group.getScrollX();
            int childBaseY = y - group.getScrollY();
            for (int i = 0; i < group.getChildCount(); i++) {
                scanBottomTabs(group.getChildAt(i), childBaseX, childBaseY, minY);
            }
        }
    }

    private void collectTexts(View view, List<String> out, int limit) {
        if (view == null || out.size() >= limit) {
            return;
        }
        if (view == button || view == bannerView || view == timetableOverlay) {
            return;
        }
        if (view instanceof TextView) {
            CharSequence cs = ((TextView) view).getText();
            if (cs != null) {
                String value = cs.toString().trim();
                if (value.length() > 0 && value.length() < 120) {
                    out.add(value);
                }
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount() && out.size() < limit; i++) {
                collectTexts(group.getChildAt(i), out, limit);
            }
        }
    }

    private boolean isSubjectScreen(List<String> texts) {
        int gradeLabels = 0;
        int koduCount = 0;
        boolean hasSubjectMarker = false;
        for (String text : texts) {
            if (GRADE_LABELS.contains(text)) {
                gradeLabels++;
            }
            if ("Kodu".equals(text)) {
                koduCount++;
            }
            if (text.startsWith("Vaata kõiki") || "Kõik hinded".equals(text)) {
                hasSubjectMarker = true;
            }
        }
        return gradeLabels >= 1 && koduCount <= 1 && !hasSubjectMarker;
    }

    private String extractGrades(List<String> texts) {
        StringBuilder sb = new StringBuilder();
        boolean skipNextGrade = false;
        for (String text : texts) {
            if (text == null) {
                continue;
            }
            String value = text.trim();
            if (SUMMARY_GRADE_LABELS.contains(value)) {
                skipNextGrade = true;
                continue;
            }
            if (GRADE_LABELS.contains(value)) {
                continue;
            }
            if (value.length() == 1 && value.charAt(0) >= '1' && value.charAt(0) <= '5') {
                if (skipNextGrade) {
                    skipNextGrade = false;
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(value);
            }
        }
        return sb.toString();
    }

    private int statusBarHeight(Activity activity) {
        try {
            int resId = activity.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (resId > 0) {
                return activity.getResources().getDimensionPixelSize(resId);
            }
        } catch (Throwable ignored) {
        }
        return dp(24);
    }

    private String findBannerTitle(List<String> texts) {
        java.util.Map<String, Integer> counts = new java.util.LinkedHashMap<String, Integer>();
        for (String text : texts) {
            if (text == null) {
                continue;
            }
            String value = text.trim();
            if (value.length() < 2 || value.length() > 32) {
                continue;
            }
            if (GRADE_LABELS.contains(value)) {
                continue;
            }
            if (value.matches("^[0-9 /.,:–\\-]+$")) {
                continue;
            }
            if ("Kodu".equals(value) || "Kalender".equals(value) || "Vestlused".equals(value)
                    || "Päevik".equals(value) || "Konto".equals(value)) {
                continue;
            }
            if (value.startsWith("Vaata") || "Kõik hinded".equals(value)) {
                continue;
            }
            Integer previous = counts.get(value);
            counts.put(value, previous == null ? 1 : previous + 1);
        }
        String best = "";
        int bestCount = 0;
        for (java.util.Map.Entry<String, Integer> entry : counts.entrySet()) {
            if (entry.getValue() > bestCount) {
                bestCount = entry.getValue();
                best = entry.getKey();
            }
        }
        return best;
    }

    private View createBanner(final Activity activity, final String title, final int mode) {
        FrameLayout container = new FrameLayout(activity);
        container.setClickable(false);
        container.setElevation(dp(2));
        container.setBackgroundColor(Color.parseColor("#0C0C0C"));

        View hairline = new View(activity);
        hairline.setBackgroundColor(Color.parseColor("#181C20"));
        FrameLayout.LayoutParams hairlineLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        hairlineLp.gravity = Gravity.BOTTOM;
        container.addView(hairline, hairlineLp);

        if (mode == 2) {
            TextView back = new TextView(activity);
            back.setText("←");
            back.setTextColor(Color.parseColor("#F1F4F7"));
            back.setTextSize(24f);
            back.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            back.setGravity(Gravity.CENTER);
            back.setClickable(true);
            back.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dispatchBack(activity);
                }
            });
            FrameLayout.LayoutParams backParams = new FrameLayout.LayoutParams(dp(44), dp(44));
            backParams.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
            backParams.leftMargin = dp(8);
            container.addView(back, backParams);
        }

        String lowerTitle = title == null ? "" : title.toLowerCase();
        boolean weekly = mode == 2 && (lowerTitle.contains("nädalaraport") || lowerTitle.contains("weekly"));
        boolean gradeFilter = mode == 1 && "Kõik hinded".equals(title);
        if (weekly) {
            TextView reload = mediumText(activity, "Обновить", 13f, Color.parseColor("#8FCBFF"));
            reload.setGravity(Gravity.CENTER);
            reload.setPadding(dp(16), 0, dp(20), 0);
            reload.setClickable(true);
            reload.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        View decorView = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
                        if (decorView instanceof ViewGroup) {
                            android.webkit.WebView web = findWebView((ViewGroup) decorView);
                            if (web != null) {
                                web.reload();
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            FrameLayout.LayoutParams reloadParams = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
            reloadParams.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
            container.addView(reload, reloadParams);
        }

        final TextView titleView = new TextView(activity);
        String displayTitle = title;
        if (mode == 1 && "Kõik hinded".equals(title)) {
            displayTitle = title + "  ⌄";
        }
        titleView.setText(displayTitle);
        titleView.setTextColor(Color.parseColor("#F1F4F7"));
        titleView.setTextSize(mode == 1 ? 20f : 18f);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        FrameLayout.LayoutParams titleParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleParams.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        titleParams.leftMargin = dp(mode == 2 ? 52 : 20);
        titleParams.rightMargin = dp(weekly ? 104 : (gradeFilter ? 168 : (mode == 1 ? 68 : 20)));
        container.addView(titleView, titleParams);

        if (gradeFilter) {
            final TextView filter = mediumText(activity, NativePatch.gradeFilterLabel(), 12f,
                    NativePatch.isGradeFilterCurrentTerm()
                            ? Color.parseColor("#8FCBFF") : Color.parseColor("#A7B0BA"));
            filter.setGravity(Gravity.CENTER_VERTICAL);
            filter.setPadding(dp(8), dp(8), dp(8), dp(8));
            filter.setClickable(true);
            filter.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    boolean next = !NativePatch.isGradeFilterCurrentTerm();
                    NativePatch.setGradeFilterCurrentTerm(next);
                    filter.setText(NativePatch.gradeFilterLabel());
                    filter.setTextColor(next ? Color.parseColor("#8FCBFF")
                            : Color.parseColor("#A7B0BA"));
                    bounceTabsForGradeRefresh(activity);
                }
            });
            FrameLayout.LayoutParams filterParams = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
            filterParams.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
            filterParams.rightMargin = dp(58);
            container.addView(filter, filterParams);
        }

        if (mode == 1) {
            if ("Vestlused".equals(title)) {
                TextView gear = new TextView(activity);
                gear.setText("⚙");
                gear.setTextColor(Color.parseColor("#A7B0BA"));
                gear.setTextSize(22f);
                gear.setGravity(Gravity.CENTER);
                FrameLayout.LayoutParams gearParams = new FrameLayout.LayoutParams(dp(44), dp(44));
                gearParams.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
                gearParams.rightMargin = dp(12);
                container.addView(gear, gearParams);
            } else {
                View profile = new View(activity) {
                    @Override
                    protected void onDraw(android.graphics.Canvas canvas) {
                        android.graphics.Paint paint = new android.graphics.Paint(
                                android.graphics.Paint.ANTI_ALIAS_FLAG);
                        float w = getWidth();
                        float h = getHeight();
                        float cx = w / 2f;
                        float cy = h / 2f;
                        float radius = Math.min(w, h) * 0.42f;
                        paint.setColor(Color.parseColor("#A7B0BA"));
                        paint.setStyle(android.graphics.Paint.Style.FILL);
                        canvas.save();
                        android.graphics.Path clip = new android.graphics.Path();
                        clip.addCircle(cx, cy, radius, android.graphics.Path.Direction.CW);
                        canvas.clipPath(clip);
                        canvas.drawCircle(cx, cy - radius * 0.22f, radius * 0.34f, paint);
                        canvas.drawCircle(cx, cy + radius * 0.72f, radius * 0.72f, paint);
                        canvas.restore();
                        paint.setStyle(android.graphics.Paint.Style.STROKE);
                        paint.setStrokeWidth(dp(1.5f));
                        paint.setColor(Color.parseColor("#4A535C"));
                        canvas.drawCircle(cx, cy, radius, paint);
                    }
                };
                FrameLayout.LayoutParams profileParams = new FrameLayout.LayoutParams(dp(36), dp(36));
                profileParams.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
                profileParams.rightMargin = dp(18);
                container.addView(profile, profileParams);
            }
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(60));
        lp.gravity = Gravity.TOP;
        lp.topMargin = statusBarHeight(activity);
        container.setLayoutParams(lp);
        return container;
    }

    private void bounceTabsForGradeRefresh(final Activity activity) {
        try {
            View root = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
            View kodu = findClickableTab(root, "Kodu");
            if (kodu != null) {
                kodu.performClick();
            }
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
                        View paevik = findClickableTab(decor, "Päevik");
                        if (paevik != null) {
                            paevik.performClick();
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, 260L);
        } catch (Throwable ignored) {
        }
    }

    private View findClickableTab(View view, String label) {
        if (view == null || view == bannerView || view == timetableOverlay) {
            return null;
        }
        CharSequence desc = view.getContentDescription();
        if (desc != null && label.equals(desc.toString().trim()) && view.isClickable()) {
            return view;
        }
        if (view instanceof TextView && !(view instanceof android.widget.Button)) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && label.equals(text.toString().trim())) {
                View current = view;
                for (int i = 0; i < 4 && current != null; i++) {
                    if (current.isClickable()) {
                        return current;
                    }
                    android.view.ViewParent parent = current.getParent();
                    current = parent instanceof View ? (View) parent : null;
                }
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View found = findClickableTab(group.getChildAt(i), label);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static final String[] TT_DAYS_SHORT = {"Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс"};
    private static final String[] TT_DAYS_FULL = {"Понедельник", "Вторник", "Среда", "Четверг", "Пятница", "Суббота", "Воскресенье"};
    private static final String[] TT_MONTHS = {"января", "февраля", "марта", "апреля", "мая", "июня",
            "июля", "августа", "сентября", "октября", "ноября", "декабря"};

    private boolean isTimetableTabActive(Activity activity, ViewGroup decor) {
        int statusBar = statusBarHeight(activity);
        scannedTimetableTab = null;
        scannedTimetableActive = false;
        try {
            scanTimetableTab(decor, 0, 0, statusBar, statusBar + dp(120));
        } catch (Throwable ignored) {
        }
        return scannedTimetableActive;
    }

    private boolean isTabTextViewActive(TextView view) {
        if (isViewSelected(view)) {
            return true;
        }
        int color = view.getCurrentTextColor();
        return Color.blue(color) > 150 && Color.blue(color) - Color.red(color) > 50;
    }

    private void scanTimetableTab(View view, int baseX, int baseY, int minY, int maxY) {
        if (view == null || view == bannerView || view == button || view == timetableOverlay) {
            return;
        }
        int width = view.getWidth();
        int height = view.getHeight();
        if (width <= 0 || height <= 0) {
            return;
        }
        int x = baseX + view.getLeft() + Math.round(view.getTranslationX());
        int y = baseY + view.getTop() + Math.round(view.getTranslationY());
        if (y > maxY || y + height < minY) {
            return;
        }
        if (view instanceof TextView && isEffectivelyVisible(view)) {
            CharSequence cs = ((TextView) view).getText();
            if (cs != null && "Tunniplaan".equals(cs.toString().trim()) && y >= minY && y <= maxY) {
                TextView textView = (TextView) view;
                if (scannedTimetableTab == null) {
                    scannedTimetableTab = textView;
                }
                if (isTabTextViewActive(textView)) {
                    scannedTimetableActive = true;
                }
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            int childBaseX = x - group.getScrollX();
            int childBaseY = y - group.getScrollY();
            for (int i = 0; i < group.getChildCount(); i++) {
                scanTimetableTab(group.getChildAt(i), childBaseX, childBaseY, minY, maxY);
            }
        }
    }

    private boolean isViewSelected(View view) {
        View current = view;
        for (int i = 0; i < 3 && current != null; i++) {
            if (current.isSelected()) {
                return true;
            }
            android.view.ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

    private void updateTimetableOverlay(final Activity activity, ViewGroup decor, boolean show) {
        if (!show) {
            hideTimetableOverlay();
            return;
        }
        if (timetableOverlay == null) {
            timetableOverlay = new FrameLayout(activity);
            timetableOverlay.setBackgroundColor(Color.parseColor("#000000"));
            timetableOverlay.setClickable(true);
            timetableOverlay.setElevation(dp(5));
            int top = statusBarHeight(activity) + dp(106);
            android.util.DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
            int decorHeight = decor.getHeight() > 0 ? decor.getHeight() : metrics.heightPixels;
            int navInset = 0;
            try {
                android.view.WindowInsets insets = decor.getRootWindowInsets();
                if (insets != null) {
                    if (Build.VERSION.SDK_INT >= 30) {
                        navInset = insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom;
                    } else {
                        navInset = insets.getSystemWindowInsetBottom();
                    }
                }
            } catch (Throwable ignored) {
            }
            int navOutsideDecor = Math.max(0, metrics.heightPixels - decorHeight);
            int effectiveNav = Math.max(0, navInset - navOutsideDecor);
            int bottom = decorHeight - effectiveNav - dp(60);
            int height = bottom - top;
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(dp(200), height));
            lp.gravity = Gravity.TOP;
            lp.topMargin = top;
            decor.addView(timetableOverlay, lp);
            renderTimetable(activity);
        }
        if (timetableOverlay.getVisibility() != View.VISIBLE) {
            timetableOverlay.setVisibility(View.VISIBLE);
        }
        long now = System.currentTimeMillis();
        if (!timetableLoading && (timetableData == null || now - timetableLoadedAt > 120000L)) {
            loadTimetable(activity);
        }
    }

    private void loadTimetable(final Activity activity) {
        if (timetableLoading) {
            return;
        }
        timetableLoading = true;
        if (timetableOverlay != null && timetableData == null) {
            renderTimetable(activity);
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                JSONObject parsed = null;
                String error = "";
                try {
                    JSONObject obj = NativePatch.fetchTimetableData();
                    if (obj.optBoolean("ok", false)) {
                        parsed = obj;
                        writeTimetableCache(activity, obj.toString());
                    } else {
                        error = obj.optString("error", "Ошибка расписания");
                    }
                } catch (Throwable t) {
                    error = t.getMessage() == null ? t.toString() : t.getMessage();
                }
                if (parsed == null) {
                    try {
                        String cached = readTimetableCache(activity);
                        if (cached != null && cached.length() > 0) {
                            JSONObject obj = new JSONObject(cached);
                            if (obj.optBoolean("ok", false)) {
                                parsed = obj;
                                error = "";
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                final JSONObject result = parsed;
                final String failure = error;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        timetableLoading = false;
                        timetableLoadedAt = System.currentTimeMillis();
                        if (result != null) {
                            timetableData = result;
                            timetableError = "";
                        } else if (timetableData == null) {
                            timetableError = failure == null || failure.length() == 0
                                    ? "Не удалось получить расписание школы"
                                    : failure;
                        }
                        if (activity == currentActivity && timetableOverlay != null
                                && timetableOverlay.getVisibility() == View.VISIBLE) {
                            renderTimetable(activity);
                        }
                    }
                });
            }
        }).start();
    }

    private void writeTimetableCache(Activity activity, String raw) {
        try {
            java.io.File file = new java.io.File(activity.getFilesDir(), "mkool-timetable.json");
            java.io.FileOutputStream out = new java.io.FileOutputStream(file);
            try {
                out.write(raw.getBytes("UTF-8"));
            } finally {
                out.close();
            }
        } catch (Throwable ignored) {
        }
    }

    private String readTimetableCache(Activity activity) {
        try {
            java.io.File file = new java.io.File(activity.getFilesDir(), "mkool-timetable.json");
            if (!file.exists()) {
                return null;
            }
            java.io.FileInputStream in = new java.io.FileInputStream(file);
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            try {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line);
                }
                return sb.toString();
            } finally {
                reader.close();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String timetableWeekRange(Calendar monday) {
        Calendar end = (Calendar) monday.clone();
        end.add(Calendar.DAY_OF_MONTH, 6);
        int m1 = monday.get(Calendar.MONTH);
        int m2 = end.get(Calendar.MONTH);
        if (m1 == m2) {
            return monday.get(Calendar.DAY_OF_MONTH) + "–" + end.get(Calendar.DAY_OF_MONTH) + " " + TT_MONTHS[m1];
        }
        return monday.get(Calendar.DAY_OF_MONTH) + " " + TT_MONTHS[m1]
                + " – " + end.get(Calendar.DAY_OF_MONTH) + " " + TT_MONTHS[m2];
    }

    private String lessonsWord(int count) {
        int mod10 = count % 10;
        int mod100 = count % 100;
        if (mod10 == 1 && mod100 != 11) {
            return "урок";
        }
        if (mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14)) {
            return "урока";
        }
        return "уроков";
    }

    private boolean timetableCellHasContent(JSONObject cell) {
        if (cell == null) {
            return false;
        }
        JSONArray entries = cell.optJSONArray("entries");
        if (entries == null) {
            return false;
        }
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i);
            if (entry == null) {
                continue;
            }
            if (entry.optString("subject", "").trim().length() > 0
                    || entry.optString("teacher", "").trim().length() > 0
                    || entry.optString("room", "").trim().length() > 0) {
                return true;
            }
        }
        return false;
    }

    private int countTimetableCells(int day, JSONArray cells) {
        if (cells == null) {
            return 0;
        }
        int count = 0;
        for (int i = 0; i < cells.length(); i++) {
            JSONObject cell = cells.optJSONObject(i);
            if (cell != null && cell.optInt("day", -1) == day && timetableCellHasContent(cell)) {
                count++;
            }
        }
        return count;
    }

    private String subjectDisplayName(String code) {
        if (code == null) {
            return "Урок";
        }
        String value = code.trim();
        if (value.length() == 0) {
            return "Урок";
        }
        if ("ÜÕ".equals(value)) return "Ühiskonnaõpetus";
        if ("A".equals(value)) return "Ajalugu";
        if ("EK".equals(value)) return "Eesti keel";
        if ("F".equals(value)) return "Füüsika";
        if ("G".equals(value)) return "Geograafia";
        if ("B".equals(value)) return "Bioloogia";
        if ("K".equals(value)) return "Keemia";
        if ("M".equals(value)) return "Matemaatika";
        if ("IK".equals(value)) return "Inglise keel";
        if ("VK".equals(value)) return "Vene keel";
        if ("KLJ".equals(value)) return "Klassijuhataja tund";
        if ("MÕ".equals(value)) return "Muusikaõpetus";
        if ("TÕ".equals(value)) return "Tööõpetus";
        if ("*LKM".equals(value)) return "Liikumisõpetus";
        return value;
    }

    private String[] splitTimeRange(String value) {
        if (value == null) {
            return null;
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("^\\s*(\\d{1,2}):(\\d{2})\\s*-\\s*(\\d{1,2}):(\\d{2})\\s*$")
                .matcher(value);
        if (!matcher.matches()) {
            return null;
        }
        return new String[]{matcher.group(1), matcher.group(2), matcher.group(3), matcher.group(4)};
    }

    private String[] timetableCellTime(JSONObject cell, JSONArray lessons) {
        int index = cell.optInt("lesson", 0);
        int span = Math.max(1, cell.optInt("span", 1));
        String first = "";
        String last = "";
        if (lessons != null) {
            JSONObject firstLesson = lessons.optJSONObject(index);
            if (firstLesson != null) {
                first = firstLesson.optString("time", "");
            }
            int endIndex = Math.min(index + span - 1, lessons.length() - 1);
            JSONObject lastLesson = lessons.optJSONObject(endIndex);
            if (lastLesson != null) {
                last = lastLesson.optString("time", "");
            }
        }
        String start = "";
        String end = "";
        String[] firstParts = splitTimeRange(first);
        if (firstParts != null) {
            start = firstParts[0] + ":" + firstParts[1];
            end = firstParts[2] + ":" + firstParts[3];
        }
        String[] lastParts = splitTimeRange(last);
        if (lastParts != null) {
            end = lastParts[2] + ":" + lastParts[3];
        }
        return new String[]{start, end};
    }

    private int timeToMinutes(String value) {
        if (value == null) {
            return -1;
        }
        String[] parts = value.split(":");
        if (parts.length != 2) {
            return -1;
        }
        try {
            return Integer.parseInt(parts[0].trim()) * 60 + Integer.parseInt(parts[1].trim());
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private TextView mediumText(Activity activity, String text, float sp, int color) {
        TextView view = label(activity, text, sp, color, false);
        try {
            view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        } catch (Throwable ignored) {
        }
        return view;
    }

    private void setTabular(TextView view) {
        try {
            view.setFontFeatureSettings("tnum");
        } catch (Throwable ignored) {
        }
    }

    private void renderTimetable(final Activity activity) {
        if (timetableOverlay == null) {
            return;
        }
        timetableOverlay.removeAllViews();
        final int textPrimary = Color.parseColor("#F1F4F7");
        final int textSecondary = Color.parseColor("#A7B0BA");
        final int textMuted = Color.parseColor("#747E88");
        final int accent = Color.parseColor("#8FCBFF");
        final int hairline = Color.parseColor("#171C21");

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(12), dp(20), 0);
        root.setBackgroundColor(Color.parseColor("#000000"));
        timetableOverlay.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        Calendar today = Calendar.getInstance();
        int todayIndex = (today.get(Calendar.DAY_OF_WEEK) + 5) % 7;
        if (timetableDay < 0) {
            timetableDay = todayIndex <= 4 ? todayIndex : 0;
        }
        Calendar monday = (Calendar) today.clone();
        monday.add(Calendar.DAY_OF_MONTH, -todayIndex);
        Calendar selectedDate = (Calendar) monday.clone();
        selectedDate.add(Calendar.DAY_OF_MONTH, timetableDay);

        String className = timetableData != null ? timetableData.optString("className", "") : "";
        if (className == null || className.length() == 0) {
            className = TIMETABLE_CLASS;
        }

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titles = new LinearLayout(activity);
        titles.setOrientation(LinearLayout.VERTICAL);

        LinearLayout titleLine = new LinearLayout(activity);
        titleLine.setOrientation(LinearLayout.HORIZONTAL);
        titleLine.setGravity(Gravity.BOTTOM);
        titleLine.addView(mediumText(activity, className, 22f, textPrimary));
        TextView weekView = label(activity, timetableWeekRange(monday), 14f, textSecondary, false);
        LinearLayout.LayoutParams weekLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        weekLp.leftMargin = dp(8);
        weekLp.bottomMargin = dp(2);
        titleLine.addView(weekView, weekLp);
        titles.addView(titleLine);

        String updated = timetableData != null ? timetableData.optString("updatedAt", "") : "";
        String subtitle;
        if (timetableLoading) {
            subtitle = "Обновление…";
        } else if (timetableError.length() > 0 && timetableData == null) {
            subtitle = "Нет связи с расписанием";
        } else if (updated.length() > 0) {
            subtitle = "Обновлено " + updated;
        } else {
            subtitle = "Расписание школы";
        }
        TextView subView = label(activity, subtitle, 11f, textMuted, false);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(2);
        titles.addView(subView, subLp);
        header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView refresh = mediumText(activity, "Обновить", 12f, textSecondary);
        refresh.setPadding(dp(8), dp(8), 0, dp(8));
        refresh.setClickable(true);
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                loadTimetable(activity);
            }
        });
        header.addView(refresh, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headerLp.bottomMargin = dp(12);
        root.addView(header, headerLp);

        final JSONArray cells = timetableData != null ? timetableData.optJSONArray("cells") : null;
        LinearLayout daysRow = new LinearLayout(activity);
        daysRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 7; i++) {
            final int dayIndex = i;
            Calendar day = (Calendar) monday.clone();
            day.add(Calendar.DAY_OF_MONTH, i);
            boolean selected = i == timetableDay;
            boolean isToday = i == todayIndex;
            boolean hasLessons = countTimetableCells(i, cells) > 0;
            LinearLayout cell = new LinearLayout(activity);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setClickable(true);
            cell.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    timetableDay = dayIndex;
                    renderTimetable(activity);
                }
            });
            TextView dayLabel = label(activity, TT_DAYS_SHORT[i], 11f,
                    selected ? textPrimary : (isToday ? textPrimary : textMuted), false);
            cell.addView(dayLabel);
            TextView dateLabel = mediumText(activity, String.valueOf(day.get(Calendar.DAY_OF_MONTH)), 16f,
                    selected ? textPrimary : (isToday ? textPrimary : textSecondary));
            setTabular(dateLabel);
            LinearLayout.LayoutParams dateLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dateLp.topMargin = dp(2);
            cell.addView(dateLabel, dateLp);
            FrameLayout indicator = new FrameLayout(activity);
            View mark = new View(activity);
            GradientDrawable markBg = new GradientDrawable();
            if (selected) {
                markBg.setColor(accent);
                markBg.setCornerRadius(dp(2));
                FrameLayout.LayoutParams markLp = new FrameLayout.LayoutParams(dp(16), dp(2));
                markLp.gravity = Gravity.CENTER;
                indicator.addView(mark, markLp);
            } else if (hasLessons) {
                markBg.setShape(GradientDrawable.OVAL);
                markBg.setColor(Color.parseColor("#46505A"));
                FrameLayout.LayoutParams markLp = new FrameLayout.LayoutParams(dp(4), dp(4));
                markLp.gravity = Gravity.CENTER;
                indicator.addView(mark, markLp);
            }
            mark.setBackground(markBg);
            LinearLayout.LayoutParams indicatorLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(4));
            indicatorLp.topMargin = dp(6);
            cell.addView(indicator, indicatorLp);
            LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(0, dp(60), 1f);
            daysRow.addView(cell, cellLp);
        }
        root.addView(daysRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout dayHeading = new LinearLayout(activity);
        dayHeading.setOrientation(LinearLayout.HORIZONTAL);
        dayHeading.setGravity(Gravity.CENTER_VERTICAL);
        String fullDate = TT_DAYS_FULL[timetableDay] + ", " + selectedDate.get(Calendar.DAY_OF_MONTH)
                + " " + TT_MONTHS[selectedDate.get(Calendar.MONTH)];
        dayHeading.addView(mediumText(activity, fullDate, 15f, textPrimary),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (timetableDay != todayIndex) {
            TextView todayBtn = mediumText(activity, "Сегодня", 12f, accent);
            todayBtn.setPadding(dp(12), dp(8), dp(8), dp(8));
            todayBtn.setClickable(true);
            todayBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    int idx = (Calendar.getInstance().get(Calendar.DAY_OF_WEEK) + 5) % 7;
                    timetableDay = idx > 4 ? 0 : idx;
                    renderTimetable(activity);
                }
            });
            dayHeading.addView(todayBtn, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        int lessonCount = countTimetableCells(timetableDay, cells);
        TextView countLabel = label(activity, lessonCount == 0 ? "нет уроков"
                : lessonCount + " " + lessonsWord(lessonCount), 12f, textMuted, false);
        setTabular(countLabel);
        dayHeading.addView(countLabel);
        LinearLayout.LayoutParams dayHeadLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dayHeadLp.topMargin = dp(12);
        dayHeadLp.bottomMargin = dp(4);
        root.addView(dayHeading, dayHeadLp);

        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, 0, 0, dp(24));
        scroll.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        if (timetableData == null) {
            if (timetableError.length() > 0) {
                LinearLayout errorBlock = new LinearLayout(activity);
                errorBlock.setOrientation(LinearLayout.VERTICAL);
                errorBlock.setPadding(0, dp(24), 0, dp(24));
                errorBlock.addView(mediumText(activity, "Не удалось загрузить расписание", 15f, textPrimary));
                TextView detail = label(activity, timetableError + "\nПроверь подключение к интернету и попробуй ещё раз.", 13f,
                        textSecondary, false);
                detail.setPadding(0, dp(8), 0, dp(12));
                errorBlock.addView(detail);
                TextView retry = mediumText(activity, "Повторить", 13f, accent);
                retry.setPadding(0, dp(8), dp(16), dp(8));
                retry.setClickable(true);
                retry.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        timetableError = "";
                        timetableLoadedAt = 0L;
                        timetableLoading = false;
                        renderTimetable(activity);
                        loadTimetable(activity);
                    }
                });
                errorBlock.addView(retry);
                list.addView(errorBlock, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else {
                TextView loading = label(activity, "Загрузка расписания…", 14f, textMuted, false);
                loading.setGravity(Gravity.CENTER);
                loading.setPadding(0, dp(56), 0, dp(56));
                list.addView(loading, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            return;
        }

        JSONArray lessons = timetableData.optJSONArray("lessons");
        List<JSONObject> dayCells = new ArrayList<JSONObject>();
        if (cells != null) {
            for (int i = 0; i < cells.length(); i++) {
                JSONObject cell = cells.optJSONObject(i);
                if (cell != null && cell.optInt("day", -1) == timetableDay && timetableCellHasContent(cell)) {
                    dayCells.add(cell);
                }
            }
        }
        java.util.Collections.sort(dayCells, new java.util.Comparator<JSONObject>() {
            @Override
            public int compare(JSONObject a, JSONObject b) {
                return a.optInt("lesson", 0) - b.optInt("lesson", 0);
            }
        });
        boolean isToday = selectedDate.get(Calendar.YEAR) == today.get(Calendar.YEAR)
                && selectedDate.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR);
        int nowMinutes = today.get(Calendar.HOUR_OF_DAY) * 60 + today.get(Calendar.MINUTE);
        int activeIndex = -1;
        int nextIndex = -1;
        if (isToday) {
            for (int i = 0; i < dayCells.size(); i++) {
                String[] times = timetableCellTime(dayCells.get(i), lessons);
                int startMinutes = timeToMinutes(times[0]);
                int endMinutes = timeToMinutes(times[1]);
                if (startMinutes >= 0 && endMinutes >= 0 && nowMinutes >= startMinutes && nowMinutes < endMinutes) {
                    activeIndex = i;
                    break;
                }
                if (startMinutes >= 0 && nowMinutes < startMinutes && nextIndex < 0) {
                    nextIndex = i;
                }
            }
        }
        if (dayCells.isEmpty()) {
            LinearLayout emptyBlock = new LinearLayout(activity);
            emptyBlock.setOrientation(LinearLayout.VERTICAL);
            emptyBlock.setGravity(Gravity.CENTER_HORIZONTAL);
            emptyBlock.setPadding(0, dp(40), 0, dp(40));
            TextView emptyTitle = mediumText(activity, "Уроков нет", 15f, textSecondary);
            emptyTitle.setGravity(Gravity.CENTER_HORIZONTAL);
            emptyBlock.addView(emptyTitle, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView emptySub = label(activity, "Свободный день", 13f, textMuted, false);
            emptySub.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams emptySubLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            emptySubLp.topMargin = dp(4);
            emptyBlock.addView(emptySub, emptySubLp);
            list.addView(emptyBlock, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return;
        }
        for (int i = 0; i < dayCells.size(); i++) {
            if (i > 0) {
                View rule = new View(activity);
                rule.setBackgroundColor(hairline);
                list.addView(rule, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
            }
            JSONObject cell = dayCells.get(i);
            String status = null;
            if (i == activeIndex) {
                status = "сейчас";
            } else if (activeIndex < 0 && i == nextIndex) {
                status = "далее";
            }
            list.addView(createTimetableRow(activity, cell, lessons, status));
        }
    }

    private View createTimetableRow(Activity activity, JSONObject cell, JSONArray lessons, String status) {
        final int textPrimary = Color.parseColor("#F1F4F7");
        final int textSecondary = Color.parseColor("#A7B0BA");
        final int textMuted = Color.parseColor("#747E88");
        final int accent = Color.parseColor("#8FCBFF");
        int lessonIndex = cell.optInt("lesson", 0);
        int span = Math.max(1, cell.optInt("span", 1));
        String[] times = timetableCellTime(cell, lessons);
        String lessonLabel = span > 1
                ? (lessonIndex + 1) + "–" + (lessonIndex + span)
                : String.valueOf(lessonIndex + 1);
        boolean activeNow = "сейчас".equals(status);

        FrameLayout container = new FrameLayout(activity);
        if (activeNow) {
            container.setBackground(rounded(Color.parseColor("#10161C"), 0, 10));
        } else {
            container.setBackgroundColor(Color.TRANSPARENT);
        }

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        row.setPadding(dp(12), dp(12), dp(12), dp(12));
        container.addView(row, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout left = new LinearLayout(activity);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView startView = mediumText(activity, times[0].length() > 0 ? times[0] : "—", 15f, textPrimary);
        setTabular(startView);
        left.addView(startView);
        if (times[1].length() > 0) {
            TextView endView = label(activity, times[1], 12f, textMuted, false);
            setTabular(endView);
            LinearLayout.LayoutParams endLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            endLp.topMargin = dp(2);
            left.addView(endView, endLp);
        }
        TextView period = label(activity, lessonLabel, 11f, textMuted, false);
        setTabular(period);
        LinearLayout.LayoutParams periodLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        periodLp.topMargin = dp(4);
        left.addView(period, periodLp);
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.WRAP_CONTENT);
        leftLp.rightMargin = dp(12);
        row.addView(left, leftLp);

        LinearLayout middle = new LinearLayout(activity);
        middle.setOrientation(LinearLayout.VERTICAL);

        int dotColor = Color.parseColor("#4E9FE8");
        String bgText = cell.optString("bg", "");
        if (bgText != null && bgText.length() > 0) {
            try {
                dotColor = Color.parseColor(bgText);
            } catch (Throwable ignored) {
            }
        }

        JSONArray entries = cell.optJSONArray("entries");
        int entryCount = entries != null ? entries.length() : 0;
        if (entryCount == 0) {
            middle.addView(mediumText(activity, "—", 15f, textPrimary));
        } else {
            String lastSubject = null;
            boolean firstSubject = true;
            for (int i = 0; i < entryCount; i++) {
                JSONObject entry = entries.optJSONObject(i);
                if (entry == null) {
                    continue;
                }
                String subject = entry.optString("subject", "").trim();
                String teacher = entry.optString("teacher", "").trim();
                String room = entry.optString("room", "").trim();
                if (!subject.equals(lastSubject)) {
                    LinearLayout subjectRow = new LinearLayout(activity);
                    subjectRow.setOrientation(LinearLayout.HORIZONTAL);
                    subjectRow.setGravity(Gravity.CENTER_VERTICAL);
                    View dot = new View(activity);
                    GradientDrawable dotBg = new GradientDrawable();
                    dotBg.setShape(GradientDrawable.OVAL);
                    dotBg.setColor(dotColor);
                    dot.setBackground(dotBg);
                    LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(6), dp(6));
                    dotLp.rightMargin = dp(8);
                    subjectRow.addView(dot, dotLp);
                    subjectRow.addView(mediumText(activity, subjectDisplayName(subject), 15f, textPrimary),
                            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    if (firstSubject && status != null) {
                        TextView chip = mediumText(activity, activeNow ? "сейчас" : "далее", 11f,
                                activeNow ? accent : textMuted);
                        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        chipLp.leftMargin = dp(8);
                        subjectRow.addView(chip, chipLp);
                    }
                    LinearLayout.LayoutParams subjectLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (!firstSubject) {
                        subjectLp.topMargin = dp(10);
                    }
                    middle.addView(subjectRow, subjectLp);
                    lastSubject = subject;
                    firstSubject = false;
                }
                LinearLayout entryRow = new LinearLayout(activity);
                entryRow.setOrientation(LinearLayout.HORIZONTAL);
                entryRow.setGravity(Gravity.CENTER_VERTICAL);
                if (entryCount > 1) {
                    TextView group = label(activity, String.valueOf(i + 1), 11f, textMuted, false);
                    setTabular(group);
                    group.setGravity(Gravity.CENTER);
                    LinearLayout.LayoutParams groupLp = new LinearLayout.LayoutParams(dp(14), ViewGroup.LayoutParams.WRAP_CONTENT);
                    groupLp.rightMargin = dp(4);
                    entryRow.addView(group, groupLp);
                }
                TextView teacherView = label(activity, teacher.length() > 0 ? teacher : "—", 13f,
                        textSecondary, false);
                entryRow.addView(teacherView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                if (room.length() > 0) {
                    TextView roomView = mediumText(activity, room, 13f, textPrimary);
                    setTabular(roomView);
                    LinearLayout.LayoutParams roomLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    roomLp.leftMargin = dp(8);
                    entryRow.addView(roomView, roomLp);
                }
                LinearLayout.LayoutParams entryLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                entryLp.topMargin = dp(4);
                middle.addView(entryRow, entryLp);
            }
        }
        row.addView(middle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return container;
    }

    private TextView createButton(final Activity activity) {
        TextView view = new TextView(activity);
        view.setText("Калькулятор");
        view.setTextColor(Color.parseColor("#8FCBFF"));
        view.setTextSize(13f);
        try {
            view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        } catch (Throwable ignored) {
        }
        view.setPadding(dp(14), dp(9), dp(14), dp(9));
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.parseColor("#0C1116"));
        background.setStroke(dp(1), Color.parseColor("#1F2A33"));
        background.setCornerRadius(dp(18));
        view.setBackground(background);
        view.setElevation(dp(4));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.BOTTOM | Gravity.END;
        lp.bottomMargin = dp(92);
        lp.rightMargin = dp(14);
        view.setLayoutParams(lp);
        view.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showCalculator(activity, lastGrades);
            }
        });
        return view;
    }

    private GradientDrawable rounded(int fill, int stroke, int radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        if (stroke != 0) {
            drawable.setStroke(dp(1), stroke);
        }
        drawable.setCornerRadius(dp(radiusDp));
        return drawable;
    }

    private TextView label(Activity activity, String text, float sp, int color, boolean bold) {
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTextColor(color);
        view.setTextSize(sp);
        if (bold) {
            view.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return view;
    }

    private static final class CalcUi {
        LinearLayout chips;
        TextView count;
        TextView average;
        TextView targetLabel;
        TextView status;
        TextView plan;
        TextView remaining;
        CalcMeterView meter;
        TextView[] targetButtons;
    }

    private static final class CalcMeterView extends View {
        private float average = 0f;
        private float threshold = 3.5f;
        private boolean reached = false;

        CalcMeterView(Activity activity) {
            super(activity);
        }

        void setValues(float avg, float thr, boolean isReached) {
            average = avg;
            threshold = thr;
            reached = isReached;
            invalidate();
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) {
                return;
            }
            android.graphics.Paint paint = new android.graphics.Paint(
                    android.graphics.Paint.ANTI_ALIAS_FLAG);
            float barHeight = h * 0.42f;
            float top = (h - barHeight) / 2f;
            float radius = barHeight / 2f;
            paint.setColor(Color.parseColor("#1A2026"));
            canvas.drawRoundRect(new android.graphics.RectF(0f, top, w, top + barHeight),
                    radius, radius, paint);
            float fraction = Math.max(0f, Math.min(1f, average / 5f));
            float fillWidth = fraction * w;
            if (fillWidth > 0.5f) {
                paint.setColor(Color.parseColor(reached ? "#7BE0A3" : "#8FCBFF"));
                canvas.drawRoundRect(new android.graphics.RectF(0f, top, fillWidth, top + barHeight),
                        radius, radius, paint);
            }
            float marker = Math.max(0f, Math.min(1f, threshold / 5f));
            float markerX = marker * w;
            paint.setColor(Color.parseColor("#9AA4AE"));
            float markerWidth = Math.max(2f, h * 0.16f);
            float left = Math.max(0f, Math.min(w - markerWidth, markerX - markerWidth / 2f));
            canvas.drawRoundRect(new android.graphics.RectF(left, 0f, left + markerWidth, h),
                    markerWidth / 2f, markerWidth / 2f, paint);
        }
    }

    private void dismissCalculator() {
        try {
            if (activeDialog != null && activeDialog.isShowing()) {
                activeDialog.dismiss();
            }
        } catch (Throwable ignored) {
        }
        activeDialog = null;
    }

    private TextView calcQuietButton(Activity activity, String text, int color) {
        TextView view = mediumText(activity, text, 13f, color);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(8), dp(8), dp(8), dp(8));
        view.setClickable(true);
        return view;
    }

    private TextView calcStepButton(Activity activity, String text) {
        TextView view = mediumText(activity, text, 18f, Color.parseColor("#F0F3F6"));
        view.setGravity(Gravity.CENTER);
        view.setBackground(rounded(Color.parseColor("#121519"), Color.parseColor("#242A31"), 10));
        view.setClickable(true);
        return view;
    }

    private void showCalculator(final Activity activity, String gradesCsv) {
        dismissCalculator();
        final List<Integer> grades = new ArrayList<Integer>();
        if (gradesCsv != null) {
            String[] parts = gradesCsv.split(",");
            for (String part : parts) {
                try {
                    int value = Integer.parseInt(part.trim());
                    if (value >= 1 && value <= 5 && grades.size() < 30) {
                        grades.add(value);
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }

        final int primaryText = Color.parseColor("#F0F3F6");
        final int secondaryText = Color.parseColor("#9AA4AE");
        final int mutedText = Color.parseColor("#6E7882");
        final int accent = Color.parseColor("#8FCBFF");
        final int surface = Color.parseColor("#121519");
        final int hairline = Color.parseColor("#242A31");

        final int[] target = {4};
        final int[] remaining = {2};

        final Dialog dialog = new Dialog(activity);
        activeDialog = dialog;
        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        final LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(20), dp(20), dp(16));
        root.setBackground(rounded(Color.parseColor("#0C0D0F"), Color.parseColor("#20252B"), 20));
        scroll.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout headerRow = new LinearLayout(activity);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = mediumText(activity, "Калькулятор оценок", 20f, primaryText);
        headerRow.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView close = label(activity, "×", 22f, secondaryText, false);
        close.setGravity(Gravity.CENTER);
        close.setClickable(true);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissCalculator();
            }
        });
        headerRow.addView(close, new LinearLayout.LayoutParams(dp(32), dp(32)));
        root.addView(headerRow);

        TextView subtitle = label(activity,
                "Оценки из предмета подставлены. Нажми на оценку, чтобы убрать", 13f,
                secondaryText, false);
        subtitle.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams subtitleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subtitleLp.topMargin = dp(4);
        subtitleLp.bottomMargin = dp(16);
        root.addView(subtitle, subtitleLp);

        LinearLayout gradesHeader = new LinearLayout(activity);
        gradesHeader.setOrientation(LinearLayout.HORIZONTAL);
        gradesHeader.setGravity(Gravity.CENTER_VERTICAL);
        gradesHeader.addView(mediumText(activity, "Оценки", 12f, secondaryText),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView countView = label(activity, "", 12f, mutedText, false);
        setTabular(countView);
        gradesHeader.addView(countView);
        root.addView(gradesHeader);

        final LinearLayout chipsContainer = new LinearLayout(activity);
        chipsContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams chipsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipsLp.topMargin = dp(8);
        root.addView(chipsContainer, chipsLp);

        TextView addTitle = mediumText(activity, "Добавить оценку", 12f, secondaryText);
        LinearLayout.LayoutParams addTitleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        addTitleLp.topMargin = dp(16);
        addTitleLp.bottomMargin = dp(8);
        root.addView(addTitle, addTitleLp);

        LinearLayout quickRow = new LinearLayout(activity);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(quickRow);
        final int[] gradeValues = {5, 4, 3, 2, 1};
        final CalcUi ui = new CalcUi();
        for (int qi = 0; qi < gradeValues.length; qi++) {
            final int gradeValue = gradeValues[qi];
            TextView b = mediumText(activity, String.valueOf(gradeValue), 16f, primaryText);
            b.setGravity(Gravity.CENTER);
            b.setBackground(rounded(surface, hairline, 10));
            b.setClickable(true);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (grades.size() >= 30) {
                        grades.remove(0);
                    }
                    grades.add(gradeValue);
                    updateCalcUi(activity, grades, target, remaining, ui);
                }
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(44), 1f);
            params.setMargins(qi == 0 ? 0 : dp(4), 0,
                    qi == gradeValues.length - 1 ? 0 : dp(4), 0);
            quickRow.addView(b, params);
        }

        LinearLayout editRow = new LinearLayout(activity);
        editRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        editLp.topMargin = dp(8);
        root.addView(editRow, editLp);
        TextView removeBtn = calcQuietButton(activity, "Убрать последнюю", secondaryText);
        removeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!grades.isEmpty()) {
                    grades.remove(grades.size() - 1);
                }
                updateCalcUi(activity, grades, target, remaining, ui);
            }
        });
        editRow.addView(removeBtn, new LinearLayout.LayoutParams(0, dp(32), 1f));
        TextView clearBtn = calcQuietButton(activity, "Очистить", mutedText);
        clearBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                grades.clear();
                updateCalcUi(activity, grades, target, remaining, ui);
            }
        });
        LinearLayout.LayoutParams clearParams = new LinearLayout.LayoutParams(0, dp(32), 1f);
        clearParams.leftMargin = dp(8);
        editRow.addView(clearBtn, clearParams);

        TextView targetTitle = mediumText(activity, "Цель за триместр", 12f, secondaryText);
        LinearLayout.LayoutParams targetTitleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        targetTitleLp.topMargin = dp(20);
        targetTitleLp.bottomMargin = dp(8);
        root.addView(targetTitle, targetTitleLp);

        LinearLayout targetRow = new LinearLayout(activity);
        targetRow.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(targetRow);
        final TextView[] targetButtons = new TextView[TARGET_ORDER.length];
        ui.targetButtons = targetButtons;
        for (int i = 0; i < TARGET_ORDER.length; i++) {
            final int targetValue = TARGET_ORDER[i];
            TextView b = mediumText(activity, String.valueOf(targetValue), 14f, secondaryText);
            b.setGravity(Gravity.CENTER);
            b.setClickable(true);
            targetButtons[i] = b;
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    target[0] = targetValue;
                    updateCalcUi(activity, grades, target, remaining, ui);
                }
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(40), 1f);
            params.setMargins(i == 0 ? 0 : dp(4), 0,
                    i == TARGET_ORDER.length - 1 ? 0 : dp(4), 0);
            targetRow.addView(b, params);
        }

        LinearLayout remainingRow = new LinearLayout(activity);
        remainingRow.setOrientation(LinearLayout.HORIZONTAL);
        remainingRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams remainingLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        remainingLp.topMargin = dp(16);
        root.addView(remainingRow, remainingLp);
        remainingRow.addView(mediumText(activity, "Осталось работ", 13f, secondaryText),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView minus = calcStepButton(activity, "−");
        minus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                remaining[0] = Math.max(0, remaining[0] - 1);
                updateCalcUi(activity, grades, target, remaining, ui);
            }
        });
        remainingRow.addView(minus, new LinearLayout.LayoutParams(dp(36), dp(36)));
        final TextView remainingView = mediumText(activity, "", 16f, primaryText);
        remainingView.setGravity(Gravity.CENTER);
        setTabular(remainingView);
        remainingRow.addView(remainingView, new LinearLayout.LayoutParams(dp(44), dp(36)));
        TextView plus = calcStepButton(activity, "+");
        plus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                remaining[0] = Math.min(30, remaining[0] + 1);
                updateCalcUi(activity, grades, target, remaining, ui);
            }
        });
        remainingRow.addView(plus, new LinearLayout.LayoutParams(dp(36), dp(36)));

        LinearLayout resultCard = new LinearLayout(activity);
        resultCard.setOrientation(LinearLayout.VERTICAL);
        resultCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        resultCard.setBackground(rounded(Color.parseColor("#111418"), Color.parseColor("#20252B"), 14));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.topMargin = dp(20);
        root.addView(resultCard, cardLp);

        LinearLayout resultTop = new LinearLayout(activity);
        resultTop.setOrientation(LinearLayout.HORIZONTAL);
        resultTop.setGravity(Gravity.CENTER_VERTICAL);
        resultCard.addView(resultTop);
        final TextView averageView = mediumText(activity, "", 32f, primaryText);
        setTabular(averageView);
        resultTop.addView(averageView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout resultCaptions = new LinearLayout(activity);
        resultCaptions.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams captionsLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        captionsLp.leftMargin = dp(12);
        resultTop.addView(resultCaptions, captionsLp);
        resultCaptions.addView(label(activity, "средний балл", 11f, mutedText, false));
        final TextView targetLabel = label(activity, "", 11f, mutedText, false);
        LinearLayout.LayoutParams targetLabelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        targetLabelLp.topMargin = dp(4);
        resultCaptions.addView(targetLabel, targetLabelLp);

        final CalcMeterView meter = new CalcMeterView(activity);
        LinearLayout.LayoutParams meterLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(14));
        meterLp.topMargin = dp(14);
        resultCard.addView(meter, meterLp);

        final TextView statusView = label(activity, "", 13f, primaryText, false);
        statusView.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusLp.topMargin = dp(12);
        resultCard.addView(statusView, statusLp);
        final TextView planView = label(activity, "", 12f, secondaryText, false);
        planView.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams planLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        planLp.topMargin = dp(8);
        resultCard.addView(planView, planLp);

        ui.chips = chipsContainer;
        ui.count = countView;
        ui.average = averageView;
        ui.targetLabel = targetLabel;
        ui.status = statusView;
        ui.plan = planView;
        ui.remaining = remainingView;
        ui.meter = meter;

        TextView done = mediumText(activity, "Готово", 15f, Color.parseColor("#0B0E11"));
        done.setGravity(Gravity.CENTER);
        done.setBackground(rounded(primaryText, 0, 10));
        done.setClickable(true);
        done.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissCalculator();
            }
        });
        LinearLayout.LayoutParams doneLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        doneLp.topMargin = dp(20);
        root.addView(done, doneLp);

        updateCalcUi(activity, grades, target, remaining, ui);

        dialog.setContentView(scroll);
        dialog.setCanceledOnTouchOutside(true);
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = (int) (activity.getResources().getDisplayMetrics().widthPixels * 0.94f);
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setGravity(Gravity.CENTER);
            try {
                WindowManager.LayoutParams lp = window.getAttributes();
                lp.dimAmount = 0.72f;
                window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                window.setAttributes(lp);
            } catch (Throwable ignored) {
            }
        }
    }

    private String plural(int n, String one, String few, String many) {
        int a = n % 10;
        int b = n % 100;
        if (a == 1 && b != 11) {
            return one;
        }
        if (a >= 2 && a <= 4 && (b < 12 || b > 14)) {
            return few;
        }
        return many;
    }

    private float thresholdFor(int target) {
        if (target == 5) {
            return 4.5f;
        }
        if (target == 4) {
            return 3.5f;
        }
        if (target == 3) {
            return 2.5f;
        }
        return 1.5f;
    }

    private void updateCalcUi(final Activity activity, final List<Integer> grades,
                              final int[] target, final int[] remaining, final CalcUi ui) {
        if (ui == null) {
            return;
        }
        final int primaryText = Color.parseColor("#F0F3F6");
        final int secondaryText = Color.parseColor("#9AA4AE");
        final int mutedText = Color.parseColor("#6E7882");
        final int accent = Color.parseColor("#8FCBFF");
        final int surface = Color.parseColor("#121519");
        final int hairline = Color.parseColor("#242A31");
        if (ui.count != null) {
            ui.count.setText(grades.size() + " " + plural(grades.size(), "оценка", "оценки", "оценок"));
        }
        if (ui.chips != null) {
            ui.chips.removeAllViews();
            if (grades.isEmpty()) {
                TextView empty = label(activity,
                        "Пока нет оценок — добавь их кнопками ниже", 13f, mutedText, false);
                empty.setPadding(0, dp(8), 0, dp(4));
                ui.chips.addView(empty);
            } else {
                LinearLayout row = null;
                for (int i = 0; i < grades.size(); i++) {
                    if (i % 6 == 0) {
                        row = new LinearLayout(activity);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        if (i > 0) {
                            rowLp.topMargin = dp(8);
                        }
                        ui.chips.addView(row, rowLp);
                    }
                    final int index = i;
                    int value = grades.get(i);
                    TextView chip = mediumText(activity, String.valueOf(value), 15f, primaryText);
                    chip.setGravity(Gravity.CENTER);
                    chip.setBackground(rounded(Color.parseColor("#15191E"), hairline, 10));
                    chip.setClickable(true);
                    chip.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            if (index < grades.size()) {
                                grades.remove(index);
                                updateCalcUi(activity, grades, target, remaining, ui);
                            }
                        }
                    });
                    LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(dp(40), dp(40));
                    chipLp.rightMargin = dp(8);
                    row.addView(chip, chipLp);
                }
            }
        }
        if (ui.targetButtons != null) {
            for (int i = 0; i < ui.targetButtons.length; i++) {
                TextView b = ui.targetButtons[i];
                if (b == null) {
                    continue;
                }
                if (TARGET_ORDER[i] == target[0]) {
                    b.setBackground(rounded(accent, 0, 10));
                    b.setTextColor(Color.parseColor("#0B0E11"));
                } else {
                    b.setBackground(rounded(surface, hairline, 10));
                    b.setTextColor(secondaryText);
                }
            }
        }
        if (ui.remaining != null) {
            ui.remaining.setText(String.valueOf(remaining[0]));
        }
        if (ui.targetLabel != null) {
            ui.targetLabel.setText("цель " + target[0]);
        }
        if (ui.average == null || ui.status == null) {
            return;
        }
        int n = grades.size();
        int sum = 0;
        for (int value : grades) {
            sum += value;
        }
        float threshold = thresholdFor(target[0]);
        if (n == 0) {
            ui.average.setText("—");
            ui.status.setTextColor(secondaryText);
            ui.status.setText("Добавь оценки, чтобы посчитать средний балл");
            if (ui.meter != null) {
                ui.meter.setValues(0f, threshold, false);
            }
            if (ui.plan != null) {
                ui.plan.setVisibility(View.GONE);
            }
            return;
        }
        float avg = (float) sum / (float) n;
        ui.average.setText(String.format(java.util.Locale.US, "%.2f", avg));
        boolean reached = avg + 0.0001f >= threshold;
        if (reached) {
            ui.status.setTextColor(Color.parseColor("#7BE0A3"));
            ui.status.setText("Для «" + target[0] + "» уже хватает");
        } else {
            int k = 0;
            while (k < 200 && (float) (sum + 5 * k) / (float) (n + k) < threshold - 0.0001f) {
                k++;
            }
            float nextAvg = (float) (sum + 5 * k) / (float) (n + k);
            ui.status.setTextColor(primaryText);
            ui.status.setText("Нужно ещё " + k + " " + plural(k, "пятёрка", "пятёрки", "пятёрок")
                    + " → " + String.format(java.util.Locale.US, "%.2f", nextAvg));
        }
        if (ui.meter != null) {
            ui.meter.setValues(avg, threshold, reached);
        }
        if (ui.plan == null) {
            return;
        }
        int rem = remaining[0];
        if (rem <= 0) {
            ui.plan.setVisibility(View.GONE);
            ui.plan.setText("");
            return;
        }
        int totalNeeded = (int) Math.ceil((double) threshold * (double) (n + rem) - 0.000001);
        int neededSum = totalNeeded - sum;
        int maxSum = 5 * rem;
        String planText;
        if (neededSum <= rem) {
            float finalAvg = (float) (sum + rem) / (float) (n + rem);
            planText = "Осталось работ: " + rem + ". Достаточно любых оценок — даже все «1» дадут "
                    + String.format(java.util.Locale.US, "%.2f", finalAvg) + ".";
        } else if (neededSum > maxSum) {
            float maxAvg = (float) (sum + maxSum) / (float) (n + rem);
            planText = "Осталось работ: " + rem + ". Не хватит даже с одними «5» — максимум "
                    + String.format(java.util.Locale.US, "%.2f", maxAvg) + ".";
        } else {
            int base = neededSum / rem;
            int rest = neededSum - base * rem;
            StringBuilder plan = new StringBuilder();
            for (int i = 0; i < rem; i++) {
                if (i > 0) {
                    plan.append(" / ");
                }
                plan.append(base + (i < rest ? 1 : 0));
            }
            float finalAvg = (float) (sum + neededSum) / (float) (n + rem);
            planText = "Осталось работ: " + rem + ". Нужна сумма " + neededSum + " из " + maxSum
                    + " — например " + plan + " → "
                    + String.format(java.util.Locale.US, "%.2f", finalAvg) + ".";
        }
        ui.plan.setVisibility(View.VISIBLE);
        ui.plan.setText(planText);
    }

}
