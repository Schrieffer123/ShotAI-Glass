package com.local.shotai.glass;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 把模型的长篇大论压回「题号. 答案」。
 *
 * 提示词已经要求只给答案，但视觉模型偶尔仍会先讲一段理由。这里做一层
 * 确定性清洗：截掉解析段、只留形如「3. A」「5. A、C」「8. 对」的行；
 * 一条都没匹配上时退化成第一句话，保证悬浮卡永远短。
 */
public final class AnswerCleaner {

    private static final String[] REASON_WORDS = {
            "因为", "所以", "根据", "首先", "其次", "然后", "因此", "综上", "解析", "分析",
            "题意", "可知", "说明", "注意", "思路", "步骤", "推理", "选项", "理由", "答案应",
    };
    private static final String[] CUT_MARKERS = {
            "解析：", "解析:", "分析：", "分析:", "解题思路", "推理过程", "详细解释", "说明：", "说明:",
    };
    private static final int MAX_LINES = 12;
    /** 「答案是 D」「故选 A、C」这类写在散文里的答案。 */
    private static final Pattern PROSE_ANSWER = Pattern.compile(
            "(?:答案|正确选项|正确答案|应选|故选|选择|选项)\\s*(?:是|为)?\\s*[:：]?\\s*"
                    + "([A-H](?:\\s*[、,，/]\\s*[A-H])*|对|错|正确|错误)");

    public static final class Outfit {
        public final String shortText;
        public final String fullText;
        public final boolean trimmed;

        Outfit(String shortText, String fullText) {
            this.shortText = shortText;
            this.fullText = fullText;
            this.trimmed = fullText != null && !fullText.equals(shortText);
        }
    }

    private AnswerCleaner() {
    }

    public static Outfit clean(String raw) {
        String full = tidy(raw);
        if (full.isEmpty()) {
            return new Outfit("", "");
        }
        String body = cutReasoning(full);

        List<String> keep = new ArrayList<>();
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (String line : body.split("\n")) {
            String s = line.trim();
            if (s.isEmpty()) {
                continue;
            }
            if (isAnswerLine(s) && seen.add(s.toLowerCase())) {
                keep.add(s);
                if (keep.size() >= MAX_LINES) {
                    break;
                }
            }
        }

        String out;
        if (!keep.isEmpty()) {
            out = String.join("\n", keep);
        } else {
            String prose = fromProse(body);
            out = prose.isEmpty() ? firstSentence(body) : prose;
        }
        if (out.isEmpty()) {
            out = full.length() > 80 ? full.substring(0, 80) + "…" : full;
        }
        return new Outfit(out, full);
    }

    /** 去掉代码块、加粗、前缀「答案：」这类噪声。 */
    private static String tidy(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.replace("\r", "").replace("**", "").replace("`", "");
        s = s.replace("\uFEFF", "");
        s = s.replaceAll("(?m)^\\s*(答案|正确答案|参考答案)\\s*[:：]\\s*", "");
        // 去掉行首的项目符号，但保留「1.」这种题号
        s = s.replaceAll("(?m)^\\s*[-*•·]\\s+", "");
        return s.trim();
    }

    /** 常见「先给答案再解释」：碰到解析类小标题就整段截断。 */
    private static String cutReasoning(String s) {
        int cut = -1;
        for (String m : CUT_MARKERS) {
            int i = s.indexOf(m);
            if (i > 0 && (cut < 0 || i < cut)) {
                cut = i;
            }
        }
        return cut > 0 ? s.substring(0, cut).trim() : s;
    }

    private static boolean isAnswerLine(String s) {
        if (s.length() > 40) {
            return false;
        }
        if (s.indexOf('。') >= 0 || s.indexOf('？') >= 0 || s.indexOf('?') >= 0) {
            return false;
        }
        for (String w : REASON_WORDS) {
            if (s.contains(w)) {
                return false;
            }
        }
        // 3. A / 12、A、B / 5：对
        if (s.matches("^\\d{1,3}\\s*[.．、:：)）]\\s*[^\\s，,。；;]{1,24}$")) {
            return true;
        }
        // 纯选项：A、B、D
        if (s.matches("^[A-Ha-h](\\s*[、,，/]\\s*[A-Ha-h])+$")) {
            return true;
        }
        // 纯判断：对 / 错 / √ / ×
        if (s.matches("^(对|错|正确|错误|√|×|✓|✗|T|F)$")) {
            return true;
        }
        return false;
    }

    /** 从一段解释里捞出最后的「答案是 X」；捞不到返回空串。 */
    private static String fromProse(String body) {
        Matcher m = PROSE_ANSWER.matcher(body);
        String last = null;
        while (m.find()) {
            last = m.group(1);
        }
        if (last == null) {
            return "";
        }
        return last.replaceAll("\\s+", "").replace(",", "、").replace("，", "、");
    }

    private static String firstSentence(String body) {
        String one = body.replace('\n', ' ').trim();
        int stop = one.indexOf('。');
        if (stop > 0) {
            one = one.substring(0, stop);
        }
        if (one.length() > 60) {
            one = one.substring(0, 60) + "…";
        }
        return one.trim();
    }
}
