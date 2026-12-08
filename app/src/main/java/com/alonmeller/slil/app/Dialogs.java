package com.alonmeller.slil.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import com.alonmeller.slil.ui.Strings;

import java.util.List;

/** The dialogs the panel asks for: menus, names, choices, progress. */
public final class Dialogs {
    private Dialogs() {}

    public interface OnPick { void pick(int index); }
    public interface OnText { void text(String s); }
    public interface OnChoices { void done(boolean[] checked, int radio); }

    static int dp(Activity a, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, a.getResources().getDisplayMetrics());
    }

    /** A list of choices. */
    public static AlertDialog menu(Activity a, String title, List<String> items, OnPick onPick) {
        return menu(a, title, null, items, onPick);
    }

    /**
     * A list of choices with a line of explanation above it.
     *
     * The note goes in the dialog's title area on purpose: a message and a list
     * both want the dialog's one content slot, and the message wins, so a
     * dialog built with both shows no list at all.
     */
    public static AlertDialog menu(Activity a, String title, String note, List<String> items, OnPick onPick) {
        String[] arr = items.toArray(new String[0]);
        AlertDialog.Builder b = new AlertDialog.Builder(a);
        if (note == null || note.isEmpty()) {
            b.setTitle(title);
        } else {
            b.setCustomTitle(titleWithNote(a, title, note));
        }
        AlertDialog d = b.setItems(arr, (dlg, which) -> onPick.pick(which)).create();
        d.show();
        return d;
    }

    /** The dialog's own title look, with a quieter line of explanation under it. */
    private static View titleWithNote(Activity a, String title, String note) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int side = dp(a, 24);
        box.setPadding(side, dp(a, 18), side, dp(a, 8));
        TextView t = new TextView(a);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        t.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        t.setTextColor(textColor(a, android.R.attr.textColorPrimary));
        box.addView(t);
        TextView n = new TextView(a);
        n.setText(note);
        n.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        n.setTextColor(textColor(a, android.R.attr.textColorSecondary));
        n.setPadding(0, dp(a, 6), 0, 0);
        box.addView(n);
        return box;
    }

    private static int textColor(Activity a, int attr) {
        android.content.res.TypedArray ta = a.obtainStyledAttributes(new int[] {attr});
        try {
            return ta.getColor(0, Color.GRAY);
        } finally {
            ta.recycle();
        }
    }

    public static void confirm(Activity a, String title, String message, String yes, Runnable onYes) {
        new AlertDialog.Builder(a)
                .setTitle(title)
                .setMessage(message)
                .setNegativeButton(Strings.get("cancel"), null)
                .setPositiveButton(yes, (d, w) -> onYes.run())
                .show();
    }

    public static void message(Activity a, String title, String message) {
        new AlertDialog.Builder(a)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(Strings.get("close"), null)
                .show();
    }

    public static void text(Activity a, String title, String initial, boolean numeric, OnText onText) {
        EditText in = new EditText(a);
        in.setSingleLine(true);
        in.setText(initial == null ? "" : initial);
        in.setSelectAllOnFocus(true);
        if (numeric) in.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        LinearLayout box = new LinearLayout(a);
        int p = dp(a, 20);
        box.setPadding(p, dp(a, 8), p, 0);
        box.addView(in, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog d = new AlertDialog.Builder(a)
                .setTitle(title)
                .setView(box)
                .setNegativeButton(Strings.get("cancel"), null)
                .setPositiveButton(Strings.get("ok"), (dlg, w) -> onText.text(in.getText().toString().trim()))
                .create();
        if (d.getWindow() != null) {
            d.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        d.show();
        in.requestFocus();
    }

    /** Tick boxes with an optional single-choice list under them (used by the merge dialog). */
    public static void choices(Activity a, String title, String note, String[] boxes, boolean[] checked,
                               String radioTitle, String[] radios, int radioChecked, OnChoices done) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = dp(a, 20);
        box.setPadding(p, dp(a, 8), p, 0);
        if (note != null) {
            TextView t = new TextView(a);
            t.setText(note);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            t.setPadding(0, 0, 0, dp(a, 10));
            box.addView(t);
        }
        final CheckBox[] cbs = new CheckBox[boxes.length];
        for (int i = 0; i < boxes.length; i++) {
            cbs[i] = new CheckBox(a);
            cbs[i].setText(boxes[i]);
            cbs[i].setChecked(checked[i]);
            box.addView(cbs[i]);
        }
        final android.widget.RadioGroup rg = new android.widget.RadioGroup(a);
        if (radios != null) {
            TextView t = new TextView(a);
            t.setText(radioTitle);
            t.setPadding(0, dp(a, 12), 0, dp(a, 2));
            box.addView(t);
            for (int i = 0; i < radios.length; i++) {
                android.widget.RadioButton rb = new android.widget.RadioButton(a);
                rb.setText(radios[i]);
                rb.setId(1000 + i);
                rg.addView(rb);
            }
            rg.check(1000 + Math.max(0, radioChecked));
            box.addView(rg);
        }
        ScrollView sv = new ScrollView(a);
        sv.addView(box);
        new AlertDialog.Builder(a)
                .setTitle(title)
                .setView(sv)
                .setNegativeButton(Strings.get("cancel"), null)
                .setPositiveButton(Strings.get("ok"), (d, w) -> {
                    boolean[] out = new boolean[cbs.length];
                    for (int i = 0; i < cbs.length; i++) out[i] = cbs[i].isChecked();
                    done.done(out, radios == null ? -1 : rg.getCheckedRadioButtonId() - 1000);
                })
                .show();
    }

    /** A progress box for long jobs; cancelling calls {@code onCancel}. */
    public static final class Progress {
        private final AlertDialog dialog;
        private final ProgressBar bar;
        private final TextView label;
        public volatile boolean cancelled;

        public Progress(Activity a, String title, Runnable onCancel) {
            LinearLayout box = new LinearLayout(a);
            box.setOrientation(LinearLayout.VERTICAL);
            int p = dp(a, 24);
            box.setPadding(p, p, p, dp(a, 8));
            label = new TextView(a);
            label.setText(title);
            box.addView(label);
            bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(1000);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(a, 12);
            box.addView(bar, lp);
            dialog = new AlertDialog.Builder(a)
                    .setView(box)
                    .setCancelable(false)
                    .setNegativeButton(Strings.get("cancel"), (d, w) -> { cancelled = true; if (onCancel != null) onCancel.run(); })
                    .create();
            dialog.show();
        }

        public void set(float fraction) { bar.setProgress((int) (Math.max(0, Math.min(1, fraction)) * 1000)); }
        public void setText(String s) { label.setText(s); }
        public void dismiss() { try { dialog.dismiss(); } catch (RuntimeException ignored) { } }
    }

    /** The guide: a long scrolling text. */
    public static void help(Activity a, CharSequence body) {
        TextView t = new TextView(a);
        t.setText(body);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        t.setLineSpacing(dp(a, 3), 1f);
        int p = dp(a, 22);
        t.setPadding(p, dp(a, 12), p, 0);
        t.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(a);
        sv.addView(t);
        new AlertDialog.Builder(a)
                .setTitle(Strings.get("menu_help"))
                .setView(sv)
                .setPositiveButton(Strings.get("close"), null)
                .show();
    }
}
