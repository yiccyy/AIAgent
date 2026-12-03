package com.aiagent.eval.devops;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.ObjectMapper;

/** Java Agent Eval 命令行入口。 */
public final class AgentEvalApplication {

    private AgentEvalApplication() { }

    /** 1、解析命令行；2、调用真实 Agent；3、生成报告并输出结果位置。 */
    public static void main(String[] args) throws Exception {
        if (has(args, "--help")) {
            printHelp();
            return;
        }
        AgentEvalRunner.Arguments arguments = parse(args);
        AgentEvalRunner.RunSummary summary = new AgentEvalRunner(new ObjectMapper()).run(arguments);
        long passed = summary.results().stream().filter(item -> item.getRuleScore() != null
            && item.getRuleScore().isPassed()).count();
        long completed = summary.results().stream()
            .filter(item -> "completed".equals(item.getExecutionStatus())).count();
        System.out.println("Java Agent Eval 完成: " + summary.output());
        System.out.println("Case 总数=" + summary.results().size()
            + "，完成=" + completed + "，规则通过=" + passed);
    }

    private static AgentEvalRunner.Arguments parse(String[] args) {
        Path evalDir = Path.of(System.getProperty("aiagent.eval.dir", "eval/排障端到端评测"));
        List<String> caseIds = new ArrayList<>();
        String baseUrl = "http://localhost:8000";
        String healthPath = "/actuator/health";
        String tenantId = "local-tenant";
        String userId = "local-user";
        String suite = "full";
        String caseFile = null;
        String outputDir = null;
        String caseType = null;
        Integer limit = null;
        String compareBaseline = null;
        String writeBaseline = null;
        boolean skipJudge = false;
        for (int index = 0; index < args.length; index++) {
            String arg = args[index];
            if (arg.startsWith("--case-id=")) { caseIds.add(arg.substring(10)); continue; }
            if (arg.equals("--skip-judge")) { skipJudge = true; continue; }
            if (arg.startsWith("--")) {
                String key = arg;
                String value = key.contains("=") ? key.substring(key.indexOf('=') + 1) : next(args, ++index, key);
                if (key.startsWith("--base-url")) { baseUrl = value; }
                else if (key.startsWith("--health-path")) { healthPath = value; }
                else if (key.startsWith("--tenant-id")) { tenantId = value; }
                else if (key.startsWith("--user-id")) { userId = value; }
                else if (key.startsWith("--suite")) { suite = value; }
                else if (key.startsWith("--case-file")) { caseFile = value; }
                else if (key.startsWith("--output-dir")) { outputDir = value; }
                else if (key.startsWith("--case-type")) { caseType = value; }
                else if (key.startsWith("--limit")) { limit = Integer.valueOf(value); }
                else if (key.startsWith("--compare-baseline")) { compareBaseline = value; }
                else if (key.startsWith("--write-baseline")) { writeBaseline = value; }
                else if (key.startsWith("--case-id")) { caseIds.add(value); }
                else { throw new IllegalArgumentException("未知参数: " + key); }
            }
        }
        return new AgentEvalRunner.Arguments(evalDir, baseUrl, healthPath, tenantId, userId, suite, caseFile,
            outputDir, caseType, limit, caseIds, compareBaseline, writeBaseline, skipJudge);
    }

    private static String next(String[] args, int index, String key) {
        if (index >= args.length) { throw new IllegalArgumentException("参数缺少值: " + key); }
        return args[index];
    }

    private static boolean has(String[] args, String target) {
        for (String arg : args) if (target.equals(arg)) return true;
        return false;
    }

    private static void printHelp() {
        System.out.println("用法: ./gradlew :eval:排障端到端评测:run --args=\"--suite smoke\"");
        System.out.println("参数: --suite smoke|development|regression|test|full|entry_development|blind_development");
        System.out.println("      --base-url http://localhost:8000 --limit 1 --case-id CASE_ID");
        System.out.println("      --compare-baseline PATH --write-baseline PATH");
        System.out.println("运行前需用 app.evaluation.enabled=true 启动 Agent 服务。");
    }
}
