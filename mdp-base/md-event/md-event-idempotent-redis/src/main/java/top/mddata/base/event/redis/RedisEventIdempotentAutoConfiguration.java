package top.mddata.base.event.redis;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import top.mddata.base.cache.CacheAutoConfigure;
import top.mddata.base.cache.repository.CacheOps;
import top.mddata.base.event.core.consume.EventConsumeGuard;
import top.mddata.base.event.core.config.EventCoreAutoConfiguration;
import top.mddata.base.event.core.config.EventProperties;

/**
 * Redis 消费防重自动配置。
 *
 * <p>生效条件：类路径存在 {@link CacheOps}、容器中存在其 Bean，且
 * {@code mdp.event.idempotency.enabled} 不为 false（默认启用）。
 * 排在 {@link CacheAutoConfigure} 之后（CacheOps 由其 @Import 的
 * RedisAutoConfigure 注册），保证 {@code ConditionalOnBean}
 * 判定时 CacheOps 的 Bean 定义已注册；业务方可自定义
 * {@link EventConsumeGuard} 覆盖默认实现。</p>
 */
@AutoConfiguration(after = {EventCoreAutoConfiguration.class, CacheAutoConfigure.class})
@ConditionalOnClass(CacheOps.class)
@ConditionalOnBean(CacheOps.class)
@ConditionalOnProperty(prefix = "mdp.event.idempotency", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class RedisEventIdempotentAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(EventConsumeGuard.class)
    public EventConsumeGuard redisEventConsumeGuard(CacheOps cacheOps,
            EventProperties eventProperties) {
        return new RedisEventConsumeGuard(cacheOps, eventProperties);
    }
}
