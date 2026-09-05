package com.aiagent.agent.config.model;

import com.aiagent.agent.config.properties.AppProperties.ModelExecutionProperties;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/** 验证摘要模型线程池的并发上限、拒绝和排队超时隔离。 */
class ModelExecutionSchedulerTests {

    private ModelExecutionScheduler scheduler;

    @AfterEach
    void closeScheduler() {
        if (scheduler != null) {
            scheduler.close();
        }
    }

    @Test
    void shouldRejectWhenModelPoolIsFull() throws InterruptedException {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        scheduler = createScheduler(1, 0, Duration.ofSeconds(1));
        Mono<String> running = scheduler.submitReactive(() -> {
            started.countDown();
            release.await(1, TimeUnit.SECONDS);
            return "running";
        });
        running.subscribe();
        assertThat(started.await(1, TimeUnit.SECONDS)).isTrue();

        Mono<String> rejected = scheduler.submitReactive(() -> "rejected");

        StepVerifier.create(rejected)
            .expectErrorMatches(scheduler::isRejected)
            .verify();
        release.countDown();
    }

    @Test
    void shouldExpireQueuedModelCallBeforeExecution() throws InterruptedException {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        scheduler = createScheduler(1, 1, Duration.ofMillis(200));
        scheduler.submitReactive(() -> {
            started.countDown();
            release.await(1, TimeUnit.SECONDS);
            return "running";
        }).subscribe();
        assertThat(started.await(1, TimeUnit.SECONDS)).isTrue();

        Mono<String> queued = scheduler.submitReactive(() -> "queued");
        TimeUnit.MILLISECONDS.sleep(250);
        release.countDown();
        StepVerifier.create(queued)
            .expectErrorMatches(scheduler::isQueueWaitExpired)
            .verify(Duration.ofSeconds(1));
    }

    private ModelExecutionScheduler createScheduler(int workers, int queueCapacity, Duration maxQueueWait) {
        ModelExecutionProperties properties = new ModelExecutionProperties();
        properties.setWorkerCount(workers);
        properties.setQueueCapacity(queueCapacity);
        properties.setMaxQueueWait(maxQueueWait);
        return new ModelExecutionScheduler(properties, new SimpleMeterRegistry());
    }
}
