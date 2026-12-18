package top.mddata.base.event.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 声明事件类型、版本和默认事务阶段。 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface MdpEventDefinition {

    /**
     * 事件的稳定类型编码，用于发布与订阅路由。
     *
     * @return 小写点分事件编码，例如 {@code console.msg-send.requested}
     */
    String type();

    /**
     * 事件载荷版本。
     *
     * @return 从 1 开始的版本号，默认 1
     */
    int version() default 1;

    /**
     * 事件默认的发布事务阶段。
     *
     * @return 发布阶段，默认 {@link PublishPhase#IMMEDIATE}
     */
    PublishPhase phase() default PublishPhase.IMMEDIATE;
}
