package com.aiagent.rag.service.service;

/**
 * BGE 中文 WordPiece 输入的保守长度估算器。
 *
 * <p>入库服务使用硅基流动 API，无法直接复用远端 Tokenizer，因此按 Unicode 码点保守计数，
 * 通过硬上限为模型保留安全余量，避免远端截断导致检索内容和向量不一致。</p>
 */
public class TokenBudgetEstimator {

    /** 估算文本 Token 数，空白不计入但其他码点按一个 Token 计算。 */
    public int estimate(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (int offset = 0; offset < text.length();) {
            int codePoint = text.codePointAt(offset);
            if (!Character.isWhitespace(codePoint)) {
                count++;
            }
            offset += Character.charCount(codePoint);
        }
        return count;
    }

    /** 按保守的码点窗口切分文本，overlap 只在最终兜底路径使用。 */
    public String sliceByCodePoint(String text, int start, int end) {
        int safeStart = text.offsetByCodePoints(0, start);
        int safeEnd = text.offsetByCodePoints(0, end);
        return text.substring(safeStart, safeEnd);
    }

    /** 返回文本码点数量，供固定窗口算法计算边界。 */
    public int codePointCount(String text) {
        return text == null ? 0 : text.codePointCount(0, text.length());
    }
}
