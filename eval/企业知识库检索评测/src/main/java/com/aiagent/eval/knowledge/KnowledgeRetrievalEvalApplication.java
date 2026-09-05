package com.aiagent.eval.knowledge;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** 企业知识库检索评测启动入口。 */
public class KnowledgeRetrievalEvalApplication {

    /**
     * 启动评测执行器。
     *
     * <p>执行步骤：1、解析命令行参数；2、调用本地 RAG 服务；3、输出 JSON 和 Markdown
     * 报告。</p>
     */
    public static void main(String[] args) throws Exception {
        if (hasHelp(args)) {
            printUsage();
            return;
        }
        EvalOptions options = EvalOptions.parse(args);
        KnowledgeRetrievalEvalRunner runner = new KnowledgeRetrievalEvalRunner(options);
        Path reportPath = runner.run();
        System.out.println("知识库检索评测完成，报告目录：" + reportPath);
    }

    /** 判断用户是否请求查看运行参数。 */
    private static boolean hasHelp(String[] args) {
        for (String arg : args) {
            if ("--help".equals(arg) || "-h".equals(arg)) {
                return true;
            }
        }
        return false;
    }

    /** 输出常用运行参数，避免用户必须阅读源码才能启动评测。 */
    private static void printUsage() {
        System.out.println("用法：./gradlew :eval:企业知识库检索评测:run --args=\"[参数]\"");
        System.out.println("参数：--case-file --endpoint --health-url --output-dir --knowledge-base-id");
        System.out.println("      --top-k --timeout-seconds --request-delay-millis --split");
    }

    /** 评测运行参数，集中保存默认值和边界校验。 */
    static class EvalOptions {

        final Path caseFile;
        final String endpoint;
        final String healthUrl;
        final Path outputDir;
        final String knowledgeBaseId;
        final int topK;
        final int timeoutSeconds;
        final int requestDelayMillis;
        final String split;

        private EvalOptions(Map<String, String> values) {
            caseFile = Path.of(value(values, "case-file", "eval/企业知识库检索评测/cases.jsonl"));
            endpoint = value(values, "endpoint", "http://localhost:8201/internal/v1/rag/search");
            healthUrl = value(values, "health-url", "http://localhost:8201/actuator/health");
            outputDir = Path.of(value(values, "output-dir", "eval/企业知识库检索评测/reports"));
            knowledgeBaseId = value(values, "knowledge-base-id", "service-description");
            topK = positiveInt(values, "top-k", 5);
            timeoutSeconds = positiveInt(values, "timeout-seconds", 60);
            requestDelayMillis = nonNegativeInt(values, "request-delay-millis", 0);
            split = value(values, "split", "development");
            if (!"development".equals(split) && !"test".equals(split)) {
                throw new IllegalArgumentException("split 只能是 development 或 test");
            }
        }

        /** 解析 `--name value` 和 `--name=value` 两种参数写法。 */
        static EvalOptions parse(String[] args) {
            Map<String, String> values = new LinkedHashMap<>();
            for (int index = 0; index < args.length; index++) {
                String arg = args[index];
                if (!arg.startsWith("--")) {
                    throw new IllegalArgumentException("不支持的参数：" + arg);
                }
                String[] pair = arg.substring(2).split("=", 2);
                if (pair.length == 2) {
                    values.put(pair[0], pair[1]);
                    continue;
                }
                if (index + 1 >= args.length || args[index + 1].startsWith("--")) {
                    throw new IllegalArgumentException("参数缺少值：" + arg);
                }
                values.put(pair[0], args[++index]);
            }
            return new EvalOptions(values);
        }

        private static String value(Map<String, String> values, String name, String defaultValue) {
            String result = values.getOrDefault(name, defaultValue).trim();
            if (result.isEmpty()) {
                throw new IllegalArgumentException(name + " 不能为空");
            }
            return result;
        }

        private static int positiveInt(Map<String, String> values, String name, int defaultValue) {
            int result = Integer.parseInt(values.getOrDefault(name, String.valueOf(defaultValue)));
            if (result < 1) {
                throw new IllegalArgumentException(name + " 必须大于 0");
            }
            return result;
        }

        private static int nonNegativeInt(Map<String, String> values, String name, int defaultValue) {
            int result = Integer.parseInt(values.getOrDefault(name, String.valueOf(defaultValue)));
            if (result < 0) {
                throw new IllegalArgumentException(name + " 不能小于 0");
            }
            return result;
        }
    }
}
