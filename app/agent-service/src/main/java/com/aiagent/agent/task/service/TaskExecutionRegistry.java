package com.aiagent.agent.task.service;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Future;
import org.springframework.stereotype.Component;

/** 记录本实例正在运行的任务，供失联收口和停机流程中断本地执行。 */
@Component
public class TaskExecutionRegistry {

    private final ConcurrentMap<String, Future<?>> executions = new ConcurrentHashMap<>();

    /** 注册任务执行句柄，后续可按任务编号精准取消。 */
    public void register(String taskId, Future<?> execution) {
        executions.put(taskId, execution);
    }

    /** 仅移除仍属于当前任务的执行句柄，避免旧线程清理掉新句柄。 */
    public void remove(String taskId, Future<?> execution) {
        executions.remove(taskId, execution);
    }

    /** 移除任务执行句柄。 */
    public void remove(String taskId) {
        executions.remove(taskId);
    }

    /** 中断本实例指定任务，返回是否存在可取消的本地执行。 */
    public boolean cancel(String taskId) {
        // 先移除句柄，兼容任务仍在执行队列中、取消后不会进入 finally 的情况。
        Future<?> execution = executions.remove(taskId);
        return execution != null && execution.cancel(true);
    }

    /** 服务停机时中断本实例所有任务。 */
    public void cancelAll() {
        executions.values().forEach(execution -> execution.cancel(true));
        executions.clear();
    }
}
