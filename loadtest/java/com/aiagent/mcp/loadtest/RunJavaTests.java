package com.aiagent.mcp.loadtest;

import java.io.PrintWriter;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

/** Gradle 用户目录不可写时，通过本地 JUnit 启动器运行相同的测试类。 */
public final class RunJavaTests {

    private RunJavaTests() {
    }

    /** 按显式类名运行测试；无参数时运行 MCP 包，任何失败都返回非零退出码。 */
    public static void main(String[] args) {
        var request = LauncherDiscoveryRequestBuilder.request();
        if (args.length == 0) {
            request.selectors(DiscoverySelectors.selectPackage("com.aiagent.mcp"));
        } else if (args.length == 2 && "--package".equals(args[0])) {
            request.selectors(DiscoverySelectors.selectPackage(args[1]));
        } else {
            for (String name : args) {
                request.selectors(DiscoverySelectors.selectClass(name));
            }
        }
        var listener = new SummaryGeneratingListener();
        var launcher = LauncherFactory.create();
        launcher.registerTestExecutionListeners(listener);
        launcher.execute(request.build());
        listener.getSummary().printTo(new PrintWriter(System.out));
        listener.getSummary().printFailuresTo(new PrintWriter(System.out));
        boolean failed = listener.getSummary().getTestsFoundCount() == 0
            || !listener.getSummary().getFailures().isEmpty();
        // 与构建工具的测试进程一致：触发 Spring 关闭钩子，释放上下文中的非守护工作线程。
        System.exit(failed ? 1 : 0);
    }
}
