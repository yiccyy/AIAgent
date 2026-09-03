import fs from "node:fs";
import path from "node:path";
import { performance } from "node:perf_hooks";

const [, , caseFile, resultFile, endpoint =
    "http://localhost:8201/internal/v1/rag/service-entry/search"] = process.argv;

if (!caseFile || !resultFile) {
    throw new Error("用法：node run-evaluation.mjs <case文件> <结果文件> [接口地址]");
}

/** 读取 JSONL Case，空行不参与评估。 */
function readCases(filePath) {
    return fs.readFileSync(filePath, "utf8")
        .split(/\r?\n/)
        .filter((line) => line.trim())
        .map((line) => JSON.parse(line));
}

/** 调用真实入口定位接口，并保留 Top3、分数、耗时和错误。 */
async function runCase(caseData) {
    const startedAt = performance.now();
    try {
        const response = await fetch(endpoint, {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({
                problemDescription: caseData.problemDescription,
                clues: caseData.clues,
            }),
        });
        const body = await response.json();
        if (!response.ok) {
            throw new Error(`HTTP ${response.status}：${JSON.stringify(body)}`);
        }
        return buildResult(caseData, body, performance.now() - startedAt);
    } catch (error) {
        return buildErrorResult(caseData, performance.now() - startedAt, error);
    }
}

/** 按接口原始顺序组合推荐和备用服务，计算正确服务的实际排名。 */
function buildResult(caseData, body, latencyMs) {
    const candidates = [body.recommendedService, ...(body.fallbackServices ?? [])]
        .filter(Boolean)
        .map((candidate) => ({
            rank: candidate.rank,
            appId: candidate.appId,
            score: candidate.score,
        }));
    const matchedIndex = candidates.findIndex(
        (candidate) => candidate.appId === caseData.expectedAppId,
    );
    return {
        caseId: caseData.caseId,
        expectedAppId: caseData.expectedAppId,
        matchedRank: matchedIndex < 0 ? null : matchedIndex + 1,
        latencyMs: Math.round(latencyMs),
        candidates,
        error: null,
    };
}

/** 单条失败独立记录，避免一个外部请求失败中断整批评估。 */
function buildErrorResult(caseData, latencyMs, error) {
    return {
        caseId: caseData.caseId,
        expectedAppId: caseData.expectedAppId,
        matchedRank: null,
        latencyMs: Math.round(latencyMs),
        candidates: [],
        error: error instanceof Error ? error.message : String(error),
    };
}

/** 计算入口定位核心指标；请求失败仍计入总 Case 数，防止隐藏稳定性问题。 */
function calculateMetrics(results) {
    const total = results.length;
    const top1Count = results.filter((result) => result.matchedRank === 1).length;
    const recall3Count = results.filter(
        (result) => result.matchedRank !== null && result.matchedRank <= 3,
    ).length;
    const reciprocalRankSum = results.reduce(
        (sum, result) => sum + (result.matchedRank ? 1 / result.matchedRank : 0),
        0,
    );
    const latencies = results.map((result) => result.latencyMs).sort((first, second) => first - second);
    return {
        total,
        top1Count,
        top1Accuracy: top1Count / total,
        recall3Count,
        recallAt3: recall3Count / total,
        mrrAt3: reciprocalRankSum / total,
        noResultCount: results.filter((result) => result.candidates.length === 0).length,
        errorCount: results.filter((result) => result.error).length,
        averageLatencyMs: Math.round(latencies.reduce((sum, value) => sum + value, 0) / total),
        p95LatencyMs: latencies[Math.max(0, Math.ceil(total * 0.95) - 1)],
    };
}

const cases = readCases(caseFile);
const results = [];

// 串行执行可避免并发请求影响延迟数据，也避免压满外部模型配额。
for (const caseData of cases) {
    const result = await runCase(caseData);
    results.push(result);
    const top1 = result.candidates[0]?.appId ?? "NO_RESULT";
    process.stdout.write(`${result.caseId} expected=${result.expectedAppId} top1=${top1} `
        + `rank=${result.matchedRank ?? "MISS"} latencyMs=${result.latencyMs}\n`);
}

const report = {
    datasetVersion: path.basename(caseFile).replace(/^cases-/, "").replace(/\.jsonl$/, ""),
    caseFile,
    generatedAt: new Date().toISOString(),
    endpoint,
    metrics: calculateMetrics(results),
    results,
};

fs.writeFileSync(resultFile, `${JSON.stringify(report, null, 2)}\n`, "utf8");
process.stdout.write(`${JSON.stringify(report.metrics, null, 2)}\n`);
