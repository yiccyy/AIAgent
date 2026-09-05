package com.aiagent.agent.task.event;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

/**
 * 验证任务事件实时通道的订阅、短暂竞态重放、终态关闭和无订阅发布行为。
 */
class TaskEventLivePublisherTests {

    @Test
    void shouldPublishEventsImmediatelyAndCloseAfterTerminalEvent() {
        TaskEventLivePublisher publisher = new TaskEventLivePublisher();
        TaskStreamEvent started = event("1-0", AgentTaskEvent.taskStarted("task-1"));
        TaskStreamEvent completed = event("2-0", AgentTaskEvent.taskCompleted("task-1", "完成", 1, List.of()));

        Flux<TaskStreamEvent> liveEvents = publisher.subscribeReactive("task-1");

        StepVerifier.create(liveEvents)
            .then(() -> publisher.publish(started))
            .expectNext(started)
            .then(() -> publisher.publish(completed))
            .expectNext(completed)
            .verifyComplete();

        assertThat(publisher.hasChannel("task-1")).isFalse();
    }

    @Test
    void shouldReplayEventPublishedBeforeConnectionSubscription() {
        TaskEventLivePublisher publisher = new TaskEventLivePublisher();
        TaskStreamEvent started = event("1-0", AgentTaskEvent.taskStarted("task-2"));

        Flux<TaskStreamEvent> liveEvents = publisher.subscribeReactive("task-2");
        publisher.publish(started);

        StepVerifier.create(liveEvents)
            .expectNext(started)
            .thenCancel()
            .verify();
    }

    @Test
    void shouldKeepDurablePublishIndependentFromMissingLiveSubscriber() {
        TaskEventLivePublisher publisher = new TaskEventLivePublisher();
        TaskStreamEvent started = event("1-0", AgentTaskEvent.taskStarted("task-3"));

        publisher.publish(started);

        assertThat(publisher.hasChannel("task-3")).isFalse();
    }

    @Test
    void shouldBroadcastOrderedEventsToMultipleConnections() {
        TaskEventLivePublisher publisher = new TaskEventLivePublisher();
        TaskStreamEvent started = event("1-0", AgentTaskEvent.taskStarted("task-4"));
        TaskStreamEvent content = event("2-0", AgentTaskEvent.contentDelta("task-4", "增量"));
        TaskStreamEvent failed = event("3-0", AgentTaskEvent.taskFailed("task-4", "FAILED", "测试失败"));
        Flux<TaskStreamEvent> firstConnection = publisher.subscribeReactive("task-4");
        Flux<TaskStreamEvent> secondConnection = publisher.subscribeReactive("task-4");

        publisher.publish(started);
        publisher.publish(content);
        publisher.publish(failed);

        StepVerifier.create(firstConnection)
            .expectNext(started, content, failed)
            .verifyComplete();
        StepVerifier.create(secondConnection)
            .expectNext(started, content, failed)
            .verifyComplete();
    }

    private TaskStreamEvent event(String id, AgentTaskEvent event) {
        return new TaskStreamEvent(id, event);
    }
}
