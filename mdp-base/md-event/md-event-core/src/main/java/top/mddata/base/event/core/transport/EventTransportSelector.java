package top.mddata.base.event.core.transport;

import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 根据 {@code mdp.event.transport} 配置与 classpath 中的运输实现选择唯一运输。
 *
 * <p>选择规则：无实现直接失败；未配置时仅一个实现自动选择、多个实现要求显式配置；
 * 配置值按 type 忽略大小写匹配，匹配不上时列出全部已存在实现，问题在启动阶段暴露。</p>
 */
public final class EventTransportSelector {

    private static final String MISSING_TRANSPORT_MESSAGE = "未找到事件运输实现，请在 Server POM 引入 "
            + "md-event-spring-impl、md-event-kafka-impl、md-event-rabbit-impl 或 md-event-rocketmq-impl";

    private EventTransportSelector() {
    }

    /**
     * 选择事件运输。
     *
     * @param transports     容器中的全部运输实现
     * @param configuredType mdp.event.transport 配置值，空白表示未配置
     * @return 选中的运输实现
     * @throws IllegalStateException 无实现、多实现未配置或配置类型无匹配
     */
    public static EventTransport select(List<EventTransport> transports, String configuredType) {
        if (transports == null || transports.isEmpty()) {
            throw new IllegalStateException(MISSING_TRANSPORT_MESSAGE);
        }
        if (!StringUtils.hasText(configuredType)) {
            return selectWhenUnconfigured(transports);
        }
        return selectByConfiguredType(transports, configuredType.trim());
    }

    private static EventTransport selectWhenUnconfigured(List<EventTransport> transports) {
        if (transports.size() == 1) {
            return transports.get(0);
        }
        String duplicatedType = findDuplicateType(transports);
        if (duplicatedType != null) {
            throw new IllegalStateException("事件运输类型重复，type=" + duplicatedType
                    + "，多个运输实现返回了相同类型，请检查运输实现 Bean 是否重复注册");
        }
        throw new IllegalStateException("存在多个事件运输实现[" + listTypes(transports)
                + "]，无法自动选择，请通过 mdp.event.transport 指定唯一运输类型");
    }

    private static EventTransport selectByConfiguredType(List<EventTransport> transports,
            String expectedType) {
        List<EventTransport> matched = transports.stream()
                .filter(transport -> transport.type().equalsIgnoreCase(expectedType))
                .toList();
        if (matched.isEmpty()) {
            throw new IllegalStateException("配置的事件运输类型不匹配，"
                    + "mdp.event.transport=" + expectedType + "，已存在实现=["
                    + listTypes(transports) + "]，请检查配置或引入对应实现模块");
        }
        if (matched.size() > 1) {
            throw new IllegalStateException("事件运输类型重复，type=" + matched.get(0).type()
                    + "，多个运输实现返回了相同类型，请检查运输实现 Bean 是否重复注册");
        }
        return matched.get(0);
    }

    /** 找到第一个被多个运输实现声明的 type；没有重复时返回 null。 */
    private static String findDuplicateType(List<EventTransport> transports) {
        return transports.stream()
                .collect(Collectors.groupingBy(EventTransport::type, Collectors.counting()))
                .entrySet().stream()
                .filter(entry -> entry.getValue() > 1)
                .map(Map.Entry::getKey)
                .sorted()
                .findFirst()
                .orElse(null);
    }

    /** 排序后拼接，保证容器中 Bean 顺序变化时异常消息仍然稳定。 */
    private static String listTypes(List<EventTransport> transports) {
        return transports.stream()
                .map(EventTransport::type)
                .sorted()
                .collect(Collectors.joining("、"));
    }
}
