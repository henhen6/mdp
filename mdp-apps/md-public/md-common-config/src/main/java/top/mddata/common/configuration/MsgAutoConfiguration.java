package top.mddata.common.configuration;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.sms4j.core.datainterface.SmsReadConfig;
import org.dromara.sms4j.core.factory.SmsFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;

/**
 * 消息（站内信、短信、邮件相关）自动配置
 *
 * @author henhen
 * @date 2025年12月28日23:36:25
 */
@Configuration
@RequiredArgsConstructor
@Slf4j
@ConditionalOnBean(SmsReadConfig.class)
public class MsgAutoConfiguration {
    private final SmsReadConfig smsReadConfig;

    /**
     * 容器刷新完成后创建全部短信实例。
     *
     * <p>本方法不是由业务代码调用，而是由 Spring 的 {@code ApplicationEventMulticaster}
     * 在 {@link ContextRefreshedEvent} 发布时自动回调。该事件由
     * {@code ConfigurableApplicationContext.refresh()} 在单例 Bean 初始化和
     * Lifecycle 组件启动完成后的刷新末期发布；在 Spring Boot 中早于
     * {@code ApplicationReadyEvent} 和启动 Runner 的执行。</p>
     *
     * <p>每个完成刷新的应用上下文都会发布一次；存在父子上下文或重复刷新时，
     * 本方法可能被回调多次。只有当前配置类生效（容器存在 {@link SmsReadConfig}）时，
     * 该监听器才会注册。</p>
     *
     * @param event 容器刷新完成事件
     */
    @EventListener
    public void init(ContextRefreshedEvent event) {
        SmsFactory.createSmsBlend(smsReadConfig);
        log.info("[通过配置读取接口创建全部短信实例] 加载成功");
    }

}
