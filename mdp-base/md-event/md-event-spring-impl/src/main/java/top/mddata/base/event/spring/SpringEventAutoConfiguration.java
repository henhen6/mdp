package top.mddata.base.event.spring;

import org.springframework.beans.factory.BeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import top.mddata.base.event.core.config.EventCoreAutoConfiguration;

/**
 * Spring 本地运输自动配置。
 *
 * <p>本配置无条件注册 {@link SpringEventTransport} Bean：容器中可以同时存在多个运输实现，
 * 由 {@link EventCoreAutoConfiguration} 中的选择器选出唯一运输，未选中的实现不会启动消费者。</p>
 */
@AutoConfiguration(after = EventCoreAutoConfiguration.class)
public class SpringEventAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(SpringEventTransport.class)
    public SpringEventTransport springEventTransport(ApplicationContext applicationContext) {
        // 运输需要按名称解析执行器，使用上下文的真实 BeanFactory 而非 ObjectFactory
        BeanFactory beanFactory = applicationContext.getAutowireCapableBeanFactory();
        return new SpringEventTransport(applicationContext, beanFactory);
    }
}
