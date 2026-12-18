package top.mddata.base.event.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 声明消费契约；事务阶段只属于发布端，不能配置在此注解上。 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface MdpEventListener {

    /**
     * 要订阅的事件类型编码。
     *
     * @return 与 {@link MdpEventDefinition#type()} 一致的事件编码
     */
    String eventType();

    /**
     * 要订阅的事件载荷版本。
     *
     * @return 从 1 开始的版本号，默认 1
     */
    int version() default 1;

    /**
     * 事件载荷的实际类型，用于 JSON 反序列化和方法参数校验。
     *
     * @return 载荷 Class
     */
    Class<?> payloadType();

    /**
     * 消费组标识。
     * 不同消费组各自收到一份事件，同一消费组的多个实例竞争消费。
     * 支持 {@code ${property:default}} 形式的 Spring 占位符。
     *
     * @return 消费组名称
     */
    String group();

    /**
     * 仅本地 Spring 运输使用的线程池名称。
     *
     * @return 具名执行器；留空时使用默认异步执行器
     */
    String executor() default "";
}
