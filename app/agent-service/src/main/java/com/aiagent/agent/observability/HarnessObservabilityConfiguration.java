package com.aiagent.agent.observability;

import org.springframework.aop.Advisor;
import org.springframework.aop.framework.autoproxy.DefaultAdvisorAutoProxyCreator;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.annotation.AnnotationMatchingPointcut;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 使用 Spring 代理装配 Harness 观测切面，不要求业务类继承基类或手工创建代理。
 */
@Configuration(proxyBeanMethods = false)
public class HarnessObservabilityConfiguration {

    /** 创建基于注解的自动代理器，只有明确标记的方法才会被拦截。 */
    @Bean
    public static DefaultAdvisorAutoProxyCreator harnessAutoProxyCreator() {
        DefaultAdvisorAutoProxyCreator creator = new DefaultAdvisorAutoProxyCreator();
        creator.setProxyTargetClass(true);
        return creator;
    }

    /** 把统一耗时拦截器绑定到方法注解，避免按包名切入产生大量无关日志。 */
    @Bean
    public HarnessTimingInterceptor harnessTimingInterceptor() {
        return new HarnessTimingInterceptor();
    }

    /** 注册方法注解切点；类级别没有注解时不会代理整个组件。 */
    @Bean
    public Advisor harnessTimingAdvisor(HarnessTimingInterceptor interceptor) {
        return new DefaultPointcutAdvisor(
            AnnotationMatchingPointcut.forMethodAnnotation(HarnessObserved.class), interceptor);
    }
}
