package com.sujian.note;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PhysFix —— 物理 / 化学符号后处理（纯 Java，无 Android 依赖，可 JVM 单测）。
 *
 * 手写识别模型（PP-OCR 通用中英模型 + 笔画序列模型）的词典里缺少物理量符号与上下标，
 * 写完公式常被认成近似的 ASCII 写法（m2、10-3、25oC、5Q、5us、3x4、+-、-> 等）。
 * 这里只在「有明显上下文」时做确定性替换：数字后跟单位 / 数字之间 / 明确的 ASCII 组合，
 * 不猜测孤立字母（A 到底是 Δ 还是 A 不动），不改动普通英文单词与中文。
 */
public final class PhysFix {
    private PhysFix() {}

    private static final String SUP = "⁰¹²³⁴⁵⁶⁷⁸⁹";

    private static String superscript(String num) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < num.length(); i++) {
            char c = num.charAt(i);
            if (c == '-') sb.append('⁻');
            else if (c == '+') sb.append('⁺');
            else if (c >= '0' && c <= '9') sb.append(SUP.charAt(c - '0'));
            else sb.append(c);
        }
        return sb.toString();
    }

    private static String rep(String s, Pattern p, String repl, List<String> fixes, boolean literalRepl) {
        Matcher m = p.matcher(s);
        if (!m.find()) return s;
        StringBuffer sb = new StringBuffer();
        String firstFrom = null, firstTo = null;
        do {
            String to;
            if (literalRepl) {
                to = repl;
            } else {
                to = m.group();
                // 支持 $1..$9 与 ${sup:N} 占位
                StringBuilder b = new StringBuilder();
                for (int i = 0; i < repl.length(); i++) {
                    char c = repl.charAt(i);
                    if (c == '$' && i + 1 < repl.length() && repl.charAt(i + 1) >= '1' && repl.charAt(i + 1) <= '9') {
                        int g = repl.charAt(i + 1) - '0';
                        if (g <= m.groupCount() && m.group(g) != null) b.append(m.group(g));
                        i++;
                    } else if (c == '^' && i + 1 < repl.length()) {
                        // ^n = 第 n 组上标化；^-n = 第 n 组带负号上标化
                        int j = i + 1;
                        boolean neg = false;
                        if (j < repl.length() && repl.charAt(j) == '-') {
                            neg = true;
                            j++;
                        }
                        if (j < repl.length() && repl.charAt(j) >= '1' && repl.charAt(j) <= '9') {
                            int g = repl.charAt(j) - '0';
                            String v = (g <= m.groupCount() && m.group(g) != null) ? m.group(g) : "";
                            b.append(superscript(neg ? "-" + v : v));
                            i = j;
                        } else {
                            b.append(c);
                        }
                    } else {
                        b.append(c);
                    }
                }
                to = b.toString();
            }
            if (firstFrom == null && !to.equals(m.group())) {
                firstFrom = m.group();
                firstTo = to;
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(to));
        } while (m.find());
        m.appendTail(sb);
        if (firstFrom != null && fixes != null) {
            String from = firstFrom.trim(), to = firstTo.trim();
            if (!from.isEmpty() && !to.isEmpty() && !from.equals(to)) fixes.add(from + "→" + to);
        }
        return sb.toString();
    }

    // 规则表（顺序重要：先长后短 / 先特定后通用）
    private static final Pattern P_MICRO_SIGN = Pattern.compile("µ");
    private static final Pattern P_TRIANGLE = Pattern.compile("[△▲]");
    private static final Pattern P_ARROW = Pattern.compile("->|—>|=>");
    private static final Pattern P_PM = Pattern.compile("\\+\\s*/\\s*-|\\+-");
    private static final Pattern P_APPROX = Pattern.compile("~=|≈=");
    private static final Pattern P_LE = Pattern.compile("<=");
    private static final Pattern P_GE = Pattern.compile(">=");
    // 幂次只认常见指数 1–12（避免把「10-20」这样的范围 / 日期误改成 10⁻²⁰），且后面紧跟中文标题时不动
    private static final Pattern P_POW10 = Pattern.compile("10\\s*\\^\\s*(-?(?:12|11|10|[1-9]))(?!\\d)(?!\\s*[\\u4e00-\\u9fff])");
    private static final Pattern P_10NEG = Pattern.compile("(?<![\\d.])10\\s*-\\s*(12|11|10|[1-9])(?!\\d)(?!\\s*[\\u4e00-\\u9fff])");
    private static final Pattern P_DEG_C = Pattern.compile("(\\d)\\s*[oO0]\\s*[cC](?![a-zA-Z])");
    private static final Pattern P_DEG_C2 = Pattern.compile("°\\s*[cC](?![a-zA-Z])");
    private static final Pattern P_OHM_NUM = Pattern.compile("(\\d)\\s*(?:ohms?|Ohms?|OHM|Q)(?![a-zA-Z])");
    private static final Pattern P_OHM_PRE = Pattern.compile("\\b([kKmM])\\s*Q(?![a-zA-Z])");
    private static final Pattern P_MICRO = Pattern.compile("(\\d)\\s*(?:u|μ|µ)(?=(?:mol|rad|Sv|Gy|Wb|Pa|Hz|mm|cm|km|ms|ns|kJ|kW|kPa|mA|mV|mF|mW)(?![a-zA-Z])|(?:s|m|g|A|F|C|T|H|V|W|J|N|L|K)(?![a-zA-Z]))");
    private static final Pattern P_MULT = Pattern.compile("(\\d)\\s*[xX*]\\s*(?=\\d)");
    private static final Pattern P_UNIT_NEG = Pattern.compile("(?<![a-zA-Z])(mm|cm|km|m|ms|s|A|K|N|J|W|V|C|F|kg|g|L|mol)-(1|2|3)(?![a-zA-Z0-9])");
    private static final Pattern P_UNIT_POS = Pattern.compile("(?<![a-zA-Z])(mm|cm|km|m|ms|s|A|K|N|J|W|V|C|F|kg|g|L|mol)(2|3)(?![a-zA-Z0-9])");

    /**
     * 对一行识别结果做物理符号后处理。fixes != null 时把每条改动记成 "原文→新文"（给 HUD / 日志用）。
     */
    public static String correct(String s, List<String> fixes) {
        if (s == null || s.isEmpty()) return s == null ? "" : s;
        // 快路径：没有任何 ASCII 触发字符也没有特殊符号就不处理
        if (!needsFix(s)) return s;
        String out = s;
        out = rep(out, P_MICRO_SIGN, "μ", fixes, true);
        out = rep(out, P_TRIANGLE, "Δ", fixes, true);
        out = rep(out, P_ARROW, "→", fixes, true);
        out = rep(out, P_PM, "±", fixes, true);
        out = rep(out, P_APPROX, "≈", fixes, true);
        out = rep(out, P_LE, "≤", fixes, true);
        out = rep(out, P_GE, "≥", fixes, true);
        out = rep(out, P_POW10, "10^1", fixes, false);
        out = rep(out, P_10NEG, "10^-1", fixes, false);
        out = rep(out, P_DEG_C, "$1°C", fixes, false);
        out = rep(out, P_DEG_C2, "°C", fixes, true);
        out = rep(out, P_OHM_NUM, "$1 Ω", fixes, false);
        out = rep(out, P_OHM_PRE, "$1Ω", fixes, false);
        out = rep(out, P_MICRO, "$1 μ", fixes, false);
        out = rep(out, P_MULT, "$1×", fixes, false);
        out = rep(out, P_UNIT_NEG, "$1^-2", fixes, false);
        out = rep(out, P_UNIT_POS, "$1^2", fixes, false);
        return out;
    }

    private static boolean needsFix(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= '0' && c <= '9') || c == 'u' || c == 'Q' || c == 'o' || c == 'O' || c == 'c' || c == 'C'
                    || c == 'x' || c == 'X' || c == '*' || c == '+' || c == '~' || c == '<' || c == '>'
                    || c == '-' || c == '^' || c == '°' || c == 'µ' || c == '△' || c == '▲' || c == '=') return true;
        }
        return false;
    }
}
