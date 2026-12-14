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
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class PatchOverlay implements Application.ActivityLifecycleCallbacks {
    private static final Set<String> GRADE_LABELS = new HashSet<String>(Arrays.asList(
            "Ülesande hinne", "Kontrolltöö hinne", "Tunnihinne", "Perioodihinne",
            "Eksamihinne", "Aastahinne", "Aastaeksami hinne", "Kooliastme hinne",
            "Оценка за задание", "Контрольная работа", "Оценка за урок", "Оценка за триместр"
    ));
    private static final int[] TARGET_ORDER = {5, 4, 3, 2};
    private static PatchOverlay instance;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Activity currentActivity;
    private TextView button;
    private View bannerView;
    private String bannerKey = "";
    private android.graphics.Bitmap bannerBitmap;
    private String lastGrades = "";
    private Dialog activeDialog;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            try {
                refresh();
            } catch (Throwable ignored) {
            }
            handler.postDelayed(this, 700L);
        }
    };

    public static void install(Application app) {
        if (instance != null) {
            return;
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
        handler.removeCallbacks(tick);
        handler.postDelayed(tick, 700L);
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
            dismissCalculator();
            removeBanner();
            removeButton();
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

    private void refresh() {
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
            button.setVisibility(View.VISIBLE);
            button.bringToFront();
        } else if (button != null) {
            button.setVisibility(View.GONE);
        }

        String topTitle = findTopTitle(activity, decor, texts);
        int mode;
        if (topTitle.length() > 0) {
            sawTopTitle = true;
            emptyTitleTicks = 0;
            if ("Konto".equals(topTitle)) {
                if (bannerView != null) {
                    bannerView.setVisibility(View.GONE);
                }
                bannerKey = "";
                return;
            }
            mode = isMainTitle(topTitle) ? 1 : 2;
        } else {
            android.webkit.WebView web = findWebView(decor);
            if (web != null) {
                String url = web.getUrl();
                if (url == null) {
                    url = "";
                }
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
                sawTopTitle = true;
                emptyTitleTicks = 0;
            } else if (sawTopTitle) {
                emptyTitleTicks++;
                if (emptyTitleTicks < 2) {
                    return;
                }
                topTitle = "Vestlused";
                mode = 2;
            } else {
                if (bannerView != null) {
                    bannerView.setVisibility(View.GONE);
                }
                bannerKey = "";
                return;
            }
        }
        String title = topTitle;
        if (title.length() == 0) {
            if (bannerView != null) {
                bannerView.setVisibility(View.GONE);
            }
            bannerKey = "";
            return;
        }
        String key = mode + "|" + title;
        if (bannerView == null || !key.equals(bannerKey)) {
            removeBanner();
            bannerView = createBanner(activity, title, mode);
            FrameLayout.LayoutParams bannerParams = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(mode == 1 ? 68 : 76));
            bannerParams.gravity = Gravity.TOP;
            bannerParams.topMargin = statusBarHeight(activity);
            decor.addView(bannerView, bannerParams);
            bannerKey = key;
        }
        bannerView.setVisibility(View.VISIBLE);
        bannerView.bringToFront();
    }

    private boolean isMainTitle(String title) {
        return "Kodu".equals(title) || "Kalender".equals(title) || "Vestlused".equals(title)
                || "Päevik".equals(title) || "Kõik hinded".equals(title);
    }

    private android.webkit.WebView findWebView(View view) {
        if (view == null || view == bannerView || view == button) {
            return null;
        }
        if (view instanceof android.webkit.WebView && view.isShown()) {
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

    private boolean sawTopTitle;
    private int emptyTitleTicks;
    private String topScanBest = "";
    private int topScanY = Integer.MAX_VALUE;
    private int topScanX = Integer.MAX_VALUE;

    private String findTopTitle(Activity activity, ViewGroup decor, List<String> fallbackTexts) {
        int statusBar = statusBarHeight(activity);
        int maxTop = statusBar + dp(60);
        int maxLeft = Math.round(activity.getResources().getDisplayMetrics().widthPixels * 0.65f);
        topScanBest = "";
        topScanY = Integer.MAX_VALUE;
        topScanX = Integer.MAX_VALUE;
        try {
            scanTopTitleView(decor, statusBar, maxTop, maxLeft);
        } catch (Throwable ignored) {
        }
        return topScanBest == null ? "" : topScanBest;
    }

    private void scanTopTitleView(View view, int statusBar, int maxTop, int maxLeft) {
        if (view == null || view == bannerView || view == button) {
            return;
        }
        if (view instanceof TextView && view.isShown()) {
            CharSequence cs = ((TextView) view).getText();
            if (cs != null) {
                String value = cs.toString().trim();
                boolean valid = value.length() >= 2 && value.length() <= 40
                        && !value.matches("^[0-9 /.,:–\\-]+$")
                        && !GRADE_LABELS.contains(value)
                        && !value.startsWith("Vaata")
                        && !"M".equals(value);
                if (valid) {
                    int[] loc = new int[2];
                    view.getLocationOnScreen(loc);
                    int x = loc[0];
                    int y = loc[1];
                    if (y >= statusBar - dp(4) && y <= maxTop && x >= 0 && x <= maxLeft) {
                        if (y < topScanY || (y == topScanY && x < topScanX)) {
                            topScanY = y;
                            topScanX = x;
                            topScanBest = value;
                        }
                    }
                }
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                scanTopTitleView(group.getChildAt(i), statusBar, maxTop, maxLeft);
            }
        }
    }

    private void collectTexts(View view, List<String> out, int limit) {
        if (view == null || out.size() >= limit) {
            return;
        }
        if (view == button || view == bannerView) {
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
        for (String text : texts) {
            if (text.length() == 1 && text.charAt(0) >= '1' && text.charAt(0) <= '5') {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(text);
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
        container.setElevation(dp(4));
        GradientDrawable clip = new GradientDrawable();
        clip.setColor(Color.parseColor("#0C0C0C"));
        int radius = dp(16);
        clip.setCornerRadii(new float[]{0, 0, 0, 0, radius, radius, radius, radius});
        container.setBackground(clip);
        container.setClipToOutline(true);

        try {
            if (bannerBitmap == null) {
                java.io.InputStream stream = activity.getAssets().open("banner_test.jpg");
                try {
                    bannerBitmap = android.graphics.BitmapFactory.decodeStream(stream);
                } finally {
                    stream.close();
                }
            }
            if (bannerBitmap != null) {
                ImageView image = new ImageView(activity);
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                image.setImageBitmap(bannerBitmap);
                image.setVisibility(View.VISIBLE);
                FrameLayout.LayoutParams imageParams = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                container.addView(image, imageParams);
            }
        } catch (Throwable error) {
            try {
                android.util.Log.e("PatchOverlay", "banner load failed", error);
            } catch (Throwable ignored) {
            }
        }

        if (mode == 2) {
            TextView back = new TextView(activity);
            back.setText("←");
            back.setTextColor(Color.parseColor("#E7E9EC"));
            back.setTextSize(22f);
            back.setTypeface(Typeface.DEFAULT_BOLD);
            back.setGravity(Gravity.CENTER);
            back.setBackground(rounded(Color.parseColor("#99000000"), 0, 20));
            back.setClickable(true);
            back.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        activity.onBackPressed();
                    } catch (Throwable ignored) {
                    }
                }
            });
            FrameLayout.LayoutParams backParams = new FrameLayout.LayoutParams(dp(40), dp(40));
            backParams.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
            backParams.leftMargin = dp(10);
            container.addView(back, backParams);
        }

        final TextView titleView = new TextView(activity);
        String displayTitle = title;
        if (mode == 1 && "Kõik hinded".equals(title)) {
            displayTitle = title + "  ⌄";
        }
        titleView.setText(displayTitle);
        titleView.setTextColor(Color.parseColor("#F3F4F6"));
        titleView.setTextSize(mode == 1 ? 20f : 16f);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setPadding(dp(12), dp(6), dp(12), dp(6));
        titleView.setBackground(rounded(Color.parseColor("#99000000"), 0, 14));
        FrameLayout.LayoutParams titleParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleParams.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        titleParams.leftMargin = dp(mode == 2 ? 60 : 16);
        titleParams.rightMargin = dp(64);
        container.addView(titleView, titleParams);

        if (mode == 1) {
            boolean gear = "Vestlused".equals(title);
            TextView accessory = new TextView(activity);
            accessory.setGravity(Gravity.CENTER);
            if (gear) {
                accessory.setText("⚙");
                accessory.setTextColor(Color.parseColor("#9CA3AF"));
                accessory.setTextSize(24f);
            } else {
                accessory.setText("M");
                accessory.setTextColor(Color.WHITE);
                accessory.setTextSize(18f);
                accessory.setTypeface(Typeface.DEFAULT_BOLD);
                GradientDrawable oval = new GradientDrawable();
                oval.setShape(GradientDrawable.OVAL);
                oval.setColor(Color.parseColor("#A19C98"));
                accessory.setBackground(oval);
            }
            FrameLayout.LayoutParams accessoryParams = new FrameLayout.LayoutParams(dp(42), dp(42));
            if (gear) {
                accessoryParams.gravity = Gravity.END | Gravity.TOP;
                accessoryParams.topMargin = dp(17);
                accessoryParams.rightMargin = dp(18);
            } else {
                accessoryParams.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
                accessoryParams.rightMargin = dp(14);
            }
            container.addView(accessory, accessoryParams);
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(mode == 1 ? 68 : 76));
        lp.gravity = Gravity.TOP;
        lp.topMargin = statusBarHeight(activity);
        container.setLayoutParams(lp);
        return container;
    }

    private TextView createButton(final Activity activity) {
        TextView view = new TextView(activity);
        view.setText("Калькулятор");
        view.setTextColor(Color.parseColor("#E7E9EC"));
        view.setTextSize(14f);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setPadding(dp(16), dp(10), dp(16), dp(10));
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.parseColor("#163A43"));
        background.setStroke(dp(1), Color.parseColor("#2A5A64"));
        background.setCornerRadius(dp(24));
        view.setBackground(background);
        view.setElevation(dp(8));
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

    private Button calcButton(Activity activity, String text, boolean primary) {
        Button button = new Button(activity);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(primary ? Color.parseColor("#05131F") : Color.parseColor("#E7E9EC"));
        button.setTextSize(14f);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(10), dp(6), dp(10), dp(6));
        if (primary) {
            button.setBackground(rounded(Color.parseColor("#4E9FE8"), 0, 10));
        } else {
            button.setBackground(rounded(Color.parseColor("#141414"), Color.parseColor("#242424"), 10));
        }
        return button;
    }

    private LinearLayout.LayoutParams lp(int width, int height, float weight) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, height);
        if (weight > 0f) {
            params.weight = weight;
        }
        return params;
    }

    private LinearLayout.LayoutParams lpWithTop(int width, int height, int topDp) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, height);
        params.topMargin = dp(topDp);
        return params;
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

    private void dismissCalculator() {
        try {
            if (activeDialog != null && activeDialog.isShowing()) {
                activeDialog.dismiss();
            }
        } catch (Throwable ignored) {
        }
        activeDialog = null;
    }

    private void showCalculator(final Activity activity, String gradesCsv) {
        dismissCalculator();
        final List<Integer> grades = new ArrayList<Integer>();
        if (gradesCsv != null) {
            String[] parts = gradesCsv.split(",");
            for (String part : parts) {
                try {
                    int value = Integer.parseInt(part.trim());
                    if (value >= 1 && value <= 5) {
                        grades.add(value);
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (grades.isEmpty()) {
            grades.add(2);
            grades.add(3);
            grades.add(3);
        }

        final int[] target = {4};
        final int[] remaining = {2};

        final Dialog dialog = new Dialog(activity);
        activeDialog = dialog;
        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        final LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(16), dp(18), dp(12));
        root.setBackground(rounded(Color.parseColor("#0C0C0C"), Color.parseColor("#1A1A1A"), 18));
        scroll.addView(root);

        root.addView(label(activity, "Калькулятор оценок", 22f, Color.parseColor("#E7E9EC"), true));
        TextView subtitle = label(activity, "Оценки из предмета уже подставлены — можно менять.", 12.5f, Color.parseColor("#8F969E"), false);
        subtitle.setPadding(0, dp(4), 0, dp(10));
        root.addView(subtitle);

        final TextView gradesView = label(activity, "", 16f, Color.parseColor("#E7E9EC"), true);
        root.addView(gradesView);

        LinearLayout quickRow = new LinearLayout(activity);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        quickRow.setPadding(0, dp(10), 0, 0);
        root.addView(quickRow);
        final int[] gradeValues = {5, 4, 3, 2, 1};
        for (int value : gradeValues) {
            Button b = calcButton(activity, String.valueOf(value), false);
            final int gradeValue = value;
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (grades.size() >= 30) {
                        grades.remove(0);
                    }
                    grades.add(gradeValue);
                    updateCalcUi(activity, grades, target, remaining, gradesView, null);
                }
            });
            LinearLayout.LayoutParams params = lp(0, dp(44), 1f);
            params.setMargins(dp(2), 0, dp(2), 0);
            quickRow.addView(b, params);
        }

        LinearLayout editRow = new LinearLayout(activity);
        editRow.setOrientation(LinearLayout.HORIZONTAL);
        editRow.setPadding(0, dp(8), 0, 0);
        root.addView(editRow);
        Button removeBtn = calcButton(activity, "Убрать", false);
        removeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!grades.isEmpty()) {
                    grades.remove(grades.size() - 1);
                }
                updateCalcUi(activity, grades, target, remaining, gradesView, null);
            }
        });
        editRow.addView(removeBtn, lp(0, dp(40), 1f));
        Button clearBtn = calcButton(activity, "Очистить", false);
        clearBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                grades.clear();
                updateCalcUi(activity, grades, target, remaining, gradesView, null);
            }
        });
        LinearLayout.LayoutParams clearParams = lp(0, dp(40), 1f);
        clearParams.setMargins(dp(8), 0, 0, 0);
        editRow.addView(clearBtn, clearParams);

        TextView targetTitle = label(activity, "Цель за триместр", 12.5f, Color.parseColor("#8F969E"), true);
        targetTitle.setPadding(0, dp(14), 0, dp(6));
        root.addView(targetTitle);

        final LinearLayout targetRow = new LinearLayout(activity);
        targetRow.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(targetRow);
        final Button[] targetButtons = new Button[TARGET_ORDER.length];
        for (int i = 0; i < TARGET_ORDER.length; i++) {
            final int targetValue = TARGET_ORDER[i];
            Button b = calcButton(activity, String.valueOf(targetValue), false);
            targetButtons[i] = b;
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    target[0] = targetValue;
                    updateCalcUi(activity, grades, target, remaining, gradesView, targetButtons);
                }
            });
            LinearLayout.LayoutParams params = lp(0, dp(42), 1f);
            params.setMargins(dp(2), 0, dp(2), 0);
            targetRow.addView(b, params);
        }

        TextView remainingTitle = label(activity, "Сколько ещё работ", 12.5f, Color.parseColor("#8F969E"), true);
        remainingTitle.setPadding(0, dp(14), 0, dp(6));
        root.addView(remainingTitle);

        final LinearLayout remainingRow = new LinearLayout(activity);
        remainingRow.setOrientation(LinearLayout.HORIZONTAL);
        remainingRow.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(remainingRow);
        Button minus = calcButton(activity, "−", false);
        minus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                remaining[0] = Math.max(0, remaining[0] - 1);
                updateCalcUi(activity, grades, target, remaining, gradesView, targetButtons);
            }
        });
        remainingRow.addView(minus, lp(dp(52), dp(40), 0f));
        final TextView remainingView = label(activity, "", 16f, Color.parseColor("#E7E9EC"), true);
        remainingView.setGravity(Gravity.CENTER);
        remainingRow.addView(remainingView, lp(0, dp(40), 1f));
        Button plus = calcButton(activity, "+", false);
        plus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                remaining[0] = Math.min(30, remaining[0] + 1);
                updateCalcUi(activity, grades, target, remaining, gradesView, targetButtons);
            }
        });
        remainingRow.addView(plus, lp(dp(52), dp(40), 0f));

        final TextView resultView = label(activity, "", 14f, Color.parseColor("#C9CED3"), false);
        resultView.setLineSpacing(dp(3), 1f);
        resultView.setPadding(0, dp(14), 0, dp(6));
        root.addView(resultView);

        Button done = calcButton(activity, "Готово", true);
        done.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissCalculator();
            }
        });
        root.addView(done, lpWithTop(ViewGroup.LayoutParams.MATCH_PARENT, dp(44), 8));

        updateCalcUi(activity, grades, target, remaining, gradesView, targetButtons, remainingView, resultView);

        dialog.setContentView(scroll);
        dialog.setCanceledOnTouchOutside(true);
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = (int) (activity.getResources().getDisplayMetrics().widthPixels * 0.92f);
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setGravity(Gravity.CENTER);
            try {
                WindowManager.LayoutParams lp = window.getAttributes();
                lp.dimAmount = 0.65f;
                window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                window.setAttributes(lp);
            } catch (Throwable ignored) {
            }
        }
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

    private void updateCalcUi(Activity activity, List<Integer> grades, int[] target, int[] remaining,
                              TextView gradesView, Button[] targetButtons) {
        updateCalcUi(activity, grades, target, remaining, gradesView, targetButtons, null, null);
    }

    private void updateCalcUi(Activity activity, List<Integer> grades, int[] target, int[] remaining,
                              TextView gradesView, Button[] targetButtons,
                              TextView remainingView, TextView resultView) {
        if (gradesView != null) {
            if (grades.isEmpty()) {
                gradesView.setText("Оценок пока нет");
            } else {
                StringBuilder sb = new StringBuilder("Оценки: ");
                for (int i = 0; i < grades.size(); i++) {
                    if (i > 0) {
                        sb.append(" / ");
                    }
                    sb.append(grades.get(i));
                }
                gradesView.setText(sb.toString());
            }
        }
        if (targetButtons != null) {
            for (int i = 0; i < targetButtons.length; i++) {
                Button b = targetButtons[i];
                if (b == null) {
                    continue;
                }
                if (TARGET_ORDER[i] == target[0]) {
                    b.setBackground(rounded(Color.parseColor("#4E9FE8"), 0, 10));
                    b.setTextColor(Color.parseColor("#05131F"));
                } else {
                    b.setBackground(rounded(Color.parseColor("#141414"), Color.parseColor("#242424"), 10));
                    b.setTextColor(Color.parseColor("#E7E9EC"));
                }
            }
        }
        if (remainingView != null) {
            remainingView.setText(remaining[0] + " " + plural(remaining[0], "работа", "работы", "работ"));
        }
        if (resultView == null) {
            return;
        }
        int n = grades.size();
        int sum = 0;
        for (int value : grades) {
            sum += value;
        }
        float threshold = thresholdFor(target[0]);
        float avg = n > 0 ? (float) sum / (float) n : 0f;
        int rem = remaining[0];
        StringBuilder out = new StringBuilder();
        if (n == 0) {
            out.append("Средний: —   ·   порог для «").append(target[0]).append("»: ")
                    .append(String.format(java.util.Locale.US, "%.2f", threshold)).append("\n\n");
            out.append("Добавь оценки кнопками выше.");
        } else {
            out.append("Средний: ").append(String.format(java.util.Locale.US, "%.2f", avg))
                    .append("   ·   порог для «").append(target[0]).append("»: ")
                    .append(String.format(java.util.Locale.US, "%.2f", threshold));
            out.append("\n\n");
            if (avg + 0.0001f >= threshold) {
                out.append("Для «").append(target[0]).append("» уже хватает. Следи, чтобы средний не опустился ниже ")
                        .append(String.format(java.util.Locale.US, "%.2f", threshold)).append(".");
            } else {
                int k = 0;
                while (k < 200 && (float) (sum + 5 * k) / (float) (n + k) < threshold - 0.0001f) {
                    k++;
                }
                float nextAvg = (float) (sum + 5 * k) / (float) (n + k);
                out.append("Минимум нужно ещё ").append(k).append(" ")
                        .append(plural(k, "пятёрка", "пятёрки", "пятёрок")).append(" → средний ")
                        .append(String.format(java.util.Locale.US, "%.2f", nextAvg)).append(".");
            }
        }
        if (rem > 0) {
            int totalNeeded = (int) Math.ceil((double) threshold * (double) (n + rem) - 0.000001);
            int neededSum = totalNeeded - sum;
            int maxSum = 5 * rem;
            out.append("\n\n");
            if (neededSum <= rem) {
                float finalAvg = (float) (sum + rem) / (float) (n + rem);
                out.append("Если осталось ").append(rem).append(" ").append(plural(rem, "работа", "работы", "работ"))
                        .append(": можно любые оценки (даже все «1» дадут ")
                        .append(String.format(java.util.Locale.US, "%.2f", finalAvg)).append(").");
            } else if (neededSum > maxSum) {
                float maxAvg = (float) (sum + maxSum) / (float) (n + rem);
                out.append("Если осталось ").append(rem).append(" ").append(plural(rem, "работа", "работы", "работ"))
                        .append(": не хватит — даже все «5» дадут максимум ")
                        .append(String.format(java.util.Locale.US, "%.2f", maxAvg)).append(".");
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
                out.append("Если осталось ").append(rem).append(" ").append(plural(rem, "работа", "работы", "работ"))
                        .append(": нужна сумма ").append(neededSum).append(" из ").append(maxSum)
                        .append(" — например ").append(plan).append(" → ")
                        .append(String.format(java.util.Locale.US, "%.2f", finalAvg)).append(".");
            }
        }
        resultView.setText(out.toString());
    }
}
