package com.sujian.note;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.Locale;

/** ColorPickerDialog —— 12 色快选 + R/G/B 滑块 + HEX 输入 + 实时预览。 */
public final class ColorPickerDialog {
    private ColorPickerDialog() {}

    public interface OnPick {
        void onPick(String hex);
    }

    public static void show(final Context ctx, String initialHex, final OnPick cb) {
        final float d = Ui.dp(ctx, 1f);
        final Dialog dlg = new Dialog(ctx);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        int init = Ink.parseColor(initialHex);
        final int[] rgb = {(init >> 16) & 255, (init >> 8) & 255, init & 255};
        final boolean[] updating = {false};
        final Refresh[] rfRef = new Refresh[1];

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) (18 * d), (int) (16 * d), (int) (18 * d), (int) (14 * d));
        box.setBackground(Ui.glass(ctx, 20f));

        // 标题
        TextView title = new TextView(ctx);
        title.setText("自定义颜色");
        title.setTextSize(16f);
        title.setTypeface(Ui.serifBold());
        title.setTextColor(Ui.TEXT_MAIN);
        box.addView(title);

        // 预览行
        LinearLayout previewRow = new LinearLayout(ctx);
        previewRow.setOrientation(LinearLayout.HORIZONTAL);
        previewRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams prlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prlp.topMargin = (int) (12 * d);
        previewRow.setLayoutParams(prlp);

        final View preview = new View(ctx);
        preview.setLayoutParams(new LinearLayout.LayoutParams((int) (46 * d), (int) (46 * d)));
        previewRow.addView(preview);

        LinearLayout pvText = new LinearLayout(ctx);
        pvText.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams pvlp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pvlp2.leftMargin = (int) (12 * d);
        pvText.setLayoutParams(pvlp2);
        TextView pvLabel = new TextView(ctx);
        pvLabel.setText("实时预览");
        pvLabel.setTextSize(10.5f);
        pvLabel.setTextColor(Ui.TEXT_SUB);
        pvText.addView(pvLabel);
        final TextView hexShow = new TextView(ctx);
        hexShow.setTextSize(15f);
        hexShow.setTypeface(Typeface.MONOSPACE);
        hexShow.setTextColor(Ui.TEXT_MAIN);
        hexShow.setPadding(0, (int) (3 * d), 0, 0);
        pvText.addView(hexShow);
        previewRow.addView(pvText);
        box.addView(previewRow);

        // 12 色快选
        GridLayout grid = new GridLayout(ctx);
        grid.setColumnCount(5);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.topMargin = (int) (14 * d);
        grid.setLayoutParams(glp);
        for (int i = 0; i < Ink.EXT_COLORS.length; i++) {
            final String hex = Ink.EXT_COLORS[i];
            View sw = new View(ctx);
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = (int) (30 * d);
            lp.height = (int) (30 * d);
            lp.setMargins((int) (8 * d), (int) (6 * d), (int) (8 * d), (int) (6 * d));
            lp.columnSpec = GridLayout.spec(i % 5);
            lp.rowSpec = GridLayout.spec(i / 5);
            sw.setLayoutParams(lp);
            sw.setBackground(Ui.oval(Ink.parseColor(hex), 0x33FFFFFF, 1 * d));
            sw.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    int c = Ink.parseColor(hex);
                    rgb[0] = (c >> 16) & 255;
                    rgb[1] = (c >> 8) & 255;
                    rgb[2] = c & 255;
                    if (rfRef[0] != null) rfRef[0].apply(false);
                }
            });
            grid.addView(sw);
        }
        box.addView(grid);

        // R/G/B 滑块
        final SeekBar[] bars = new SeekBar[3];
        final TextView[] vals = new TextView[3];
        final String[] names = {"R", "G", "B"};
        for (int ch = 0; ch < 3; ch++) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = (int) (4 * d);
            row.setLayoutParams(rlp);

            TextView name = new TextView(ctx);
            name.setText(names[ch]);
            name.setTextSize(11.5f);
            name.setTypeface(Ui.medium());
            name.setTextColor(Ui.TEXT_SUB);
            name.setLayoutParams(new LinearLayout.LayoutParams((int) (18 * d), ViewGroup.LayoutParams.WRAP_CONTENT));
            row.addView(name);

            SeekBar sb = new SeekBar(ctx);
            sb.setMax(255);
            sb.setProgress(rgb[ch]);
            sb.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            sb.setProgressTintList(Ui.tint(0xFFF06A4A));
            sb.setThumbTintList(Ui.tint(0xFFF6F1E6));
            sb.setProgressBackgroundTintList(Ui.tint(0x33FFFFFF));
            row.addView(sb);

            TextView val = new TextView(ctx);
            val.setText(String.valueOf(rgb[ch]));
            val.setTextSize(11.5f);
            val.setTypeface(Typeface.MONOSPACE);
            val.setTextColor(Ui.TEXT_MAIN);
            val.setGravity(Gravity.END);
            val.setLayoutParams(new LinearLayout.LayoutParams((int) (36 * d), ViewGroup.LayoutParams.WRAP_CONTENT));
            row.addView(val);

            final int c = ch;
            sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    if (updating[0] || !fromUser) return;
                    rgb[c] = progress;
                    if (rfRef[0] != null) rfRef[0].apply(false);
                }

                @Override
                public void onStartTrackingTouch(SeekBar seekBar) {
                }

                @Override
                public void onStopTrackingTouch(SeekBar seekBar) {
                }
            });
            bars[ch] = sb;
            vals[ch] = val;
            box.addView(row);
        }

        // HEX 输入
        final EditText hexIn = new EditText(ctx);
        hexIn.setText(Ink.toHex(Color.rgb(rgb[0], rgb[1], rgb[2])));
        hexIn.setTextSize(14f);
        hexIn.setTypeface(Typeface.MONOSPACE);
        hexIn.setTextColor(Ui.TEXT_MAIN);
        hexIn.setSingleLine(true);
        hexIn.setFilters(new InputFilter[]{new InputFilter.LengthFilter(7)});
        hexIn.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        hexIn.setBackground(Ui.rrStroke(0x1FFFFFFF, 10 * d, 0x33FFFFFF, 1 * d));
        hexIn.setPadding((int) (12 * d), (int) (9 * d), (int) (12 * d), (int) (9 * d));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = (int) (12 * d);
        hexIn.setLayoutParams(hlp);
        box.addView(hexIn);

        rfRef[0] = new Refresh(rgb, updating, bars, vals, hexShow, preview, hexIn, d);

        hexIn.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (updating[0]) return;
                String t = s.toString().trim();
                if (!Ink.isValidHex(t)) return;
                int c = Ink.parseColor(t);
                rgb[0] = (c >> 16) & 255;
                rgb[1] = (c >> 8) & 255;
                rgb[2] = c & 255;
                rfRef[0].apply(true);
            }
        });

        // 底部按钮
        LinearLayout btns = new LinearLayout(ctx);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.END);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = (int) (14 * d);
        btns.setLayoutParams(blp);

        TextView cancel = new TextView(ctx);
        cancel.setText("取消");
        cancel.setTextSize(13f);
        cancel.setTypeface(Ui.medium());
        cancel.setTextColor(0xFFCFC9BD);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding((int) (18 * d), (int) (9 * d), (int) (18 * d), (int) (9 * d));
        cancel.setBackground(Ui.rrStroke(0x1FFFFFFF, 999 * d, 0x33FFFFFF, 1 * d));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKb(ctx, hexIn);
                dlg.dismiss();
            }
        });
        btns.addView(cancel);

        TextView ok = new TextView(ctx);
        ok.setText("确定");
        ok.setTextSize(13f);
        ok.setTypeface(Ui.medium());
        ok.setTextColor(Color.WHITE);
        ok.setGravity(Gravity.CENTER);
        ok.setPadding((int) (22 * d), (int) (9 * d), (int) (22 * d), (int) (9 * d));
        ok.setBackground(Ui.accent(ctx));
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.leftMargin = (int) (10 * d);
        ok.setLayoutParams(olp);
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKb(ctx, hexIn);
                String hex = String.format(Locale.US, "#%02x%02x%02x", rgb[0], rgb[1], rgb[2]);
                dlg.dismiss();
                if (cb != null) cb.onPick(hex);
            }
        });
        btns.addView(ok);
        box.addView(btns);

        rfRef[0].apply(false);

        dlg.setContentView(box);
        Window win = dlg.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.setLayout(Ui.dpi(ctx, 366f), WindowManager.LayoutParams.WRAP_CONTENT);
            win.setGravity(Gravity.CENTER);
            WindowManager.LayoutParams wlp = win.getAttributes();
            wlp.dimAmount = 0.55f;
            win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            win.setAttributes(wlp);
        }
        dlg.show();
    }

    private static void hideKb(Context ctx, View v) {
        try {
            InputMethodManager imm = (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
        } catch (Throwable ignored) {
        }
    }

    /** 同步预览色、HEX 文本与滑块数值。 */
    private static final class Refresh {
        private final int[] rgb;
        private final boolean[] updating;
        private final SeekBar[] bars;
        private final TextView[] vals;
        private final TextView hexShow;
        private final View preview;
        private final EditText hexIn;
        private final float d;

        Refresh(int[] rgb, boolean[] updating, SeekBar[] bars, TextView[] vals,
                TextView hexShow, View preview, EditText hexIn, float d) {
            this.rgb = rgb;
            this.updating = updating;
            this.bars = bars;
            this.vals = vals;
            this.hexShow = hexShow;
            this.preview = preview;
            this.hexIn = hexIn;
            this.d = d;
        }

        void apply(boolean fromHex) {
            int color = Color.rgb(rgb[0], rgb[1], rgb[2]);
            String hex = Ink.toHex(color);
            updating[0] = true;
            hexShow.setText(hex);
            preview.setBackground(Ui.oval(color, 0x55FFFFFF, 1.5f * d));
            for (int i = 0; i < 3; i++) {
                if (bars[i].getProgress() != rgb[i]) bars[i].setProgress(rgb[i]);
                vals[i].setText(String.valueOf(rgb[i]));
            }
            if (!fromHex) {
                String cur = hexIn.getText().toString();
                if (!cur.equalsIgnoreCase(hex)) {
                    hexIn.setText(hex);
                    hexIn.setSelection(hexIn.getText().length());
                }
            }
            updating[0] = false;
        }
    }
}
