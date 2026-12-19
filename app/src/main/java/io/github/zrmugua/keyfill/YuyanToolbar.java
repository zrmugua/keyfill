package io.github.zrmugua.keyfill;

import android.annotation.SuppressLint;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.inputmethodservice.InputMethodService;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Hosts the inline autofill row inside Yuyan IME's CandidatesBar.
 *
 * <p>Yuyan release builds are minified, so only the CandidatesBar class name and its resource id are
 * relied upon. Everything else is located structurally: the bar holds a horizontal menu container
 * (header, Yuyan logo, flower-typeface chip, menu list, hide-keyboard button) and a vertical
 * container for composing text and candidates.</p>
 */
@SuppressLint("ViewConstructor")
final class YuyanToolbar extends LinearLayout implements ImeToolbar, ViewTreeObserver.OnPreDrawListener {
    private static final String KEYBOARD_PACKAGE = "com.yuyan.pinyin";

    /**
     * The last bound CandidatesBar. Inline requests arrive while the keyboard is still hidden, when the
     * bar cannot be found in the window; Yuyan keeps re-tinting it on theme changes, so it still tells
     * the current theme brightness.
     */
    private static WeakReference<ViewGroup> lastHost = new WeakReference<>(null);

    private final ViewGroup candidate;
    private final Rect logoBounds = new Rect();
    private final Map<View, Float> savedAlphas = new IdentityHashMap<>();
    private final List<GradientDrawable> slotShapes = new ArrayList<>();
    /** Text brightness and keyboard brightness the pill fill currently matches. */
    private boolean dark;
    private boolean keyboardDark;
    /** Brightness requested for the card text, and whether the request carried both styles. */
    private final boolean requestDark;
    private final boolean followsSystem;
    private int logoInset;
    private final int leftPad;
    private final int rightPad;
    private final int heightPx;

    /**
     * @param requestDark   IME brightness when the inline request was created; the card text is rendered for it
     * @param followsSystem whether the request carried light and dark styles, so the system re-renders the
     *                      card text whenever the system night mode changes
     */
    static YuyanToolbar bind(ViewGroup candidate, boolean requestDark, boolean followsSystem) {
        if (menuContainer(candidate) == null) {
            AutofillModule.log("Yuyan toolbar bindings unavailable");
            return null;
        }
        lastHost = new WeakReference<>(candidate);
        return new YuyanToolbar(candidate, requestDark, followsSystem);
    }

    /** Locates the CandidatesBar by resource id when its class name is not recognised. */
    static ViewGroup findHost(InputMethodService service) {
        Dialog window = service.getWindow();
        if (window == null || window.getWindow() == null) {
            return null;
        }
        View decor = window.getWindow().getDecorView();
        int id = decor.getResources().getIdentifier("candidates_bar", "id", KEYBOARD_PACKAGE);
        View found = id == 0 ? null : decor.findViewById(id);
        return found instanceof ViewGroup group && menuContainer(group) != null ? group : null;
    }

    static boolean isDark(InputMethodService service) {
        Dialog window = service.getWindow();
        if (window != null && window.getWindow() != null) {
            ViewGroup host = findCandidatesBar(window.getWindow().getDecorView());
            if (host == null) {
                host = findHost(service);
            }
            if (host == null) {
                host = lastHost.get();
            }
            Boolean themed = host == null ? null : themeIsDark(host);
            if (themed != null) {
                return themed;
            }
        }
        return isNightConfig(service);
    }

    private YuyanToolbar(ViewGroup candidate, boolean requestDark, boolean followsSystem) {
        super(candidate.getContext());
        this.candidate = candidate;
        this.requestDark = requestDark;
        this.followsSystem = followsSystem;
        dark = textDark();
        keyboardDark = keyboardIsDark();
        logoInset = resolveLogoInset();
        leftPad = dp(6);
        rightPad = dp(10);
        heightPx = Math.min(dp(34), Math.max(dp(28), candidate.getHeight() - dp(10)));
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(leftPad, 0, rightPad, 0);
        setBackgroundColor(Color.TRANSPARENT);
        setClickable(true);
        setVisibility(INVISIBLE);
    }

    @Override
    public LinearLayout bar() {
        return this;
    }

    @Override
    public int cardHeight() {
        return heightPx;
    }

    @Override
    public int availableWidth(boolean hasPinned, int pinnedGapPx) {
        int width = candidate.getWidth() - logoInset - candidate.getPaddingLeft()
                - candidate.getPaddingRight() - leftPad - rightPad;
        if (hasPinned) {
            width -= heightPx + pinnedGapPx;
        }
        return width;
    }

    @Override
    public Drawable cardBackground(boolean pinned, boolean isDark) {
        // The pill follows the brightness the system rendered the card text for, keeping it readable.
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(heightPx / 2f);
        shape.setColor(pillFill(dark, keyboardDark));
        slotShapes.add(shape);
        return new RippleDrawable(ColorStateList.valueOf(dark ? 0x24ffffff : 0x19000000), shape, null);
    }

    @Override
    public View attach(ViewGroup host) {
        RelativeLayout.LayoutParams params = new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        params.leftMargin = logoInset;
        host.addView(this, params);
        bringToFront();
        return this;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnPreDrawListener(this);
    }

    @Override
    protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnPreDrawListener(this);
        restoreMenuViews();
        super.onDetachedFromWindow();
    }

    @Override
    public boolean onPreDraw() {
        if (candidate.getChildAt(candidate.getChildCount() - 1) != this) {
            bringToFront();
        }
        syncTheme();
        int currentInset = resolveLogoInset();
        if (currentInset != logoInset && getLayoutParams() instanceof RelativeLayout.LayoutParams params) {
            logoInset = currentInset;
            params.leftMargin = currentInset;
            setLayoutParams(params);
        }
        LinearLayout menu = menuContainer(candidate);
        boolean show = canShowSuggestions(menu);
        setVisibility(show ? VISIBLE : INVISIBLE);
        if (show) {
            fadeMenuViews(menu);
        } else {
            restoreMenuViews();
        }
        return true;
    }

    /**
     * Keeps the pill readable: a Yuyan theme switch the system does not know about leaves the card text
     * rendered for the old brightness until the next request, so the pill follows the text, not the theme.
     */
    private void syncTheme() {
        boolean currentDark = textDark();
        boolean currentKeyboardDark = keyboardIsDark();
        if (currentDark == dark && currentKeyboardDark == keyboardDark) {
            return;
        }
        dark = currentDark;
        keyboardDark = currentKeyboardDark;
        int fill = pillFill(currentDark, currentKeyboardDark);
        for (GradientDrawable shape : slotShapes) {
            shape.setColor(fill);
        }
    }

    private boolean keyboardIsDark() {
        Boolean themed = themeIsDark(candidate);
        return themed != null ? themed : isNightConfig(candidate.getContext());
    }

    private boolean textDark() {
        return followsSystem ? systemNight() : requestDark;
    }

    /**
     * Suggestions replace the idle toolbar only: composing text, candidates, panel headers (clipboard,
     * phrases, keyboard switcher, height adjustment) and open panels keep the native bar.
     */
    private boolean canShowSuggestions(LinearLayout menu) {
        if (menu == null || !menu.isShown()) {
            return false;
        }
        for (int i = 0; i < candidate.getChildCount(); i++) {
            View child = candidate.getChildAt(i);
            if (child != this && child != menu && child.isShown()) {
                return false;
            }
        }
        ImageView logo = logo(menu);
        if (logo == null || !logo.isShown()) {
            return false;
        }
        // Yuyan tags the logo with Boolean.TRUE while a non-keyboard panel (settings, emoji, clipboard) is open.
        if (Boolean.TRUE.equals(logo.getTag())) {
            return false;
        }
        for (int i = 0; i < menu.getChildCount(); i++) {
            View child = menu.getChildAt(i);
            if (child == logo) {
                break;
            }
            if (child.isShown()) {
                return false;
            }
        }
        return true;
    }

    private void fadeMenuViews(LinearLayout menu) {
        ImageView logo = logo(menu);
        boolean afterLogo = false;
        for (int i = 0; i < menu.getChildCount(); i++) {
            View child = menu.getChildAt(i);
            if (child == logo) {
                afterLogo = true;
                continue;
            }
            if (!afterLogo) {
                continue;
            }
            if (!savedAlphas.containsKey(child)) {
                savedAlphas.put(child, child.getAlpha());
            }
            if (child.getAlpha() != 0f) {
                child.setAlpha(0f);
            }
        }
    }

    private void restoreMenuViews() {
        for (Map.Entry<View, Float> entry : savedAlphas.entrySet()) {
            entry.getKey().setAlpha(entry.getValue());
        }
        savedAlphas.clear();
    }

    private int resolveLogoInset() {
        LinearLayout menu = menuContainer(candidate);
        ImageView logo = menu == null ? null : logo(menu);
        if (logo != null && logo.getWidth() > 0) {
            logoBounds.set(0, 0, logo.getWidth(), logo.getHeight());
            candidate.offsetDescendantRectToMyCoords(logo, logoBounds);
            return Math.max(0, logoBounds.right - candidate.getPaddingLeft());
        }
        return dp(50);
    }

    /** The idle toolbar: the horizontal LinearLayout child of CandidatesBar. */
    private static LinearLayout menuContainer(ViewGroup candidate) {
        for (int i = 0; i < candidate.getChildCount(); i++) {
            if (candidate.getChildAt(i) instanceof LinearLayout layout
                    && !(layout instanceof YuyanToolbar)
                    && layout.getOrientation() == LinearLayout.HORIZONTAL
                    && logo(layout) != null) {
                return layout;
            }
        }
        return null;
    }

    /** The Yuyan settings logo: the first direct ImageView child of the idle toolbar. */
    private static ImageView logo(LinearLayout menu) {
        for (int i = 0; i < menu.getChildCount(); i++) {
            if (menu.getChildAt(i) instanceof ImageView image) {
                return image;
            }
        }
        return null;
    }

    /** Yuyan tints its toolbar text with the active theme's key text color; light text means a dark theme. */
    private static Boolean themeIsDark(ViewGroup candidate) {
        LinearLayout menu = menuContainer(candidate);
        TextView label = menu == null ? null : findTextView(menu);
        if (label == null) {
            return null;
        }
        int color = label.getCurrentTextColor();
        double luminance = (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) / 255d;
        return luminance > 0.5;
    }

    private static TextView findTextView(View view) {
        if (view instanceof TextView text) {
            return text;
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findTextView(group.getChildAt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static ViewGroup findCandidatesBar(View root) {
        if (root instanceof ViewGroup group) {
            if (KeyboardTarget.YUYAN.containerClass.equals(group.getClass().getName()) && group.isShown()) {
                return group;
            }
            for (int i = 0; i < group.getChildCount(); i++) {
                ViewGroup found = findCandidatesBar(group.getChildAt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static boolean isNightConfig(Context context) {
        return (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    private static boolean systemNight() {
        return (Resources.getSystem().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    /**
     * Translucent fills blend into a keyboard of the same brightness; when the card text was rendered for the
     * other brightness (theme switched since the request), a solid fill keeps the light text readable.
     */
    private static int pillFill(boolean dark, boolean keyboardDark) {
        if (dark && !keyboardDark) {
            return 0xf0333538;
        }
        return pillFill(dark);
    }

    private static int pillFill(boolean dark) {
        return dark ? 0x1fffffff : 0xccffffff;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
