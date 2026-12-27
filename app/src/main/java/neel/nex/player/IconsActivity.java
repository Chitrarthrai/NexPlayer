package neel.nex.player;

import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** App-icon picker (7.0.0): borderless preview, five choices, Apply.
 *
 *  Tapping a choice only previews it. Apply commits the choice,
 *  switches the launcher alias and restarts NexPlayer, so the
 *  launcher and every in-app stock-icon use change together. */
public class IconsActivity extends ThemedActivity {
    private String current;
    private String selected;
    private ImageView preview;
    private TextView previewName;
    private TextView previewState;
    private Button apply;
    private final View[] rows = new View[AppIcons.VALUES.length];
    private final ImageView[] checks = new ImageView[AppIcons.VALUES.length];
    private boolean applying;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_icons);
        current = AppIcons.current(this);
        selected = current;
        preview = findViewById(R.id.iconPreview);
        previewName = findViewById(R.id.iconPreviewName);
        previewState = findViewById(R.id.iconPreviewState);
        apply = findViewById(R.id.btnApplyIcon);
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        buildOptions();
        showSelected(false);
        apply.setOnClickListener(v -> applySelected());
        animateIn();
    }

    private void buildOptions() {
        LinearLayout options = findViewById(R.id.iconOptions);
        int pad = dp(16), iconSize = dp(52), checkSize = dp(26);
        for (int i = 0; i < AppIcons.VALUES.length; i++) {
            final String value = AppIcons.VALUES[i];
            if (i > 0) {
                View divider = new View(this);
                divider.setBackgroundColor(Themes.color(this, R.attr.nexDivider));
                options.addView(divider, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
            }
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(72));
            row.setPadding(pad, dp(10), pad, dp(10));
            row.setClickable(true);
            row.setFocusable(true);
            row.setForeground(getDrawable(R.drawable.ripple_r16));

            ImageView icon = new ImageView(this);
            AppIcons.show(icon, value);
            icon.setContentDescription(getString(AppIcons.labelRes(value)));
            row.addView(icon, new LinearLayout.LayoutParams(iconSize, iconSize));

            TextView label = new TextView(this);
            label.setText(AppIcons.labelRes(value));
            label.setTextSize(16);
            label.setTextColor(Themes.color(this, R.attr.nexText));
            label.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            labelParams.setMarginStart(dp(14));
            row.addView(label, labelParams);

            ImageView check = new ImageView(this);
            check.setImageResource(R.drawable.ic_check_circle);
            check.setContentDescription(null);
            check.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            row.addView(check, new LinearLayout.LayoutParams(checkSize, checkSize));

            row.setOnClickListener(v -> {
                if (applying || value.equals(selected)) return;
                selected = value;
                showSelected(true);
            });
            rows[i] = row;
            checks[i] = check;
            options.addView(row, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
        }
    }

    private void showSelected(boolean animate) {
        if (animate) {
            preview.animate().cancel();
            preview.setAlpha(0.35f);
            preview.setScaleX(0.94f);
            preview.setScaleY(0.94f);
        }
        AppIcons.show(preview, selected);
        previewName.setText(AppIcons.labelRes(selected));
        previewState.setText(selected.equals(current)
                ? R.string.icons_current : R.string.icons_selected);
        if (animate) {
            preview.animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(220)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
            previewName.setAlpha(0f);
            previewName.animate().alpha(1f).setDuration(180).start();
        }
        for (int i = 0; i < AppIcons.VALUES.length; i++) {
            boolean on = AppIcons.VALUES[i].equals(selected);
            rows[i].setBackgroundColor(on
                    ? Themes.color(this, R.attr.nexAccentSoft)
                    : 0x00000000);
            rows[i].setSelected(on);
            String name = getString(AppIcons.labelRes(AppIcons.VALUES[i]));
            rows[i].setContentDescription(on
                    ? getString(AppIcons.VALUES[i].equals(current)
                            ? R.string.icon_option_current
                            : R.string.icon_option_selected, name)
                    : name);
            ImageView check = checks[i];
            if (on && check.getVisibility() != View.VISIBLE) {
                check.setVisibility(View.VISIBLE);
                check.setScaleX(0.6f);
                check.setScaleY(0.6f);
                check.setAlpha(0f);
                check.animate().scaleX(1f).scaleY(1f).alpha(1f)
                        .setDuration(180)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
            } else if (!on) {
                check.animate().cancel();
                check.setVisibility(View.INVISIBLE);
            }
        }
        boolean changed = !selected.equals(current);
        apply.setEnabled(changed && !applying);
        apply.animate().alpha(changed ? 1f : 0.45f).setDuration(160).start();
    }

    private void applySelected() {
        if (applying || selected.equals(current)) return;
        applying = true;
        apply.setEnabled(false);
        preview.animate().scaleX(0.96f).scaleY(0.96f)
                .setDuration(140)
                .withEndAction(() -> {
                    if (!AppIcons.applyAndRestart(this, selected)) {
                        applying = false;
                        preview.setScaleX(1f);
                        preview.setScaleY(1f);
                        showSelected(false);
                        Toast.makeText(this, R.string.icons_apply_failed,
                                Toast.LENGTH_LONG).show();
                    }
                }).start();
    }

    /** Same soft rise the rest of the app uses: preview first, then
     *  the option card, no hard pop-in. */
    private void animateIn() {
        View options = findViewById(R.id.iconOptions);
        preview.setAlpha(0f);
        preview.setTranslationY(dp(10));
        preview.animate().alpha(1f).translationY(0f).setDuration(260)
                .setInterpolator(new DecelerateInterpolator()).start();
        options.setAlpha(0f);
        options.setTranslationY(dp(14));
        options.animate().alpha(1f).translationY(0f).setDuration(300)
                .setStartDelay(50)
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
