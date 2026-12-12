package top.mddata.console.enumeration.system;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import top.mddata.base.interfaces.BaseEnum;

import java.util.stream.Stream;

/**
 * 系统配置输入组件
 * [取值为前端 useVbenForm 的 ComponentType；为空时按数据类型默认：1-Input 2-InputNumber 3-RadioGroup]
 * Switch 与 Checkbox 均为布尔控件（等价可选，仅样式不同），仅限布尔类型配置使用。
 * @author henhen6
 * @since 2025/12/10
 */
@Getter
@RequiredArgsConstructor
@Schema(title = "ConfigComponentEnum", description = "系统配置输入组件-枚举")
public enum ConfigComponentEnum implements BaseEnum<String> {
    INPUT("Input", "单行文本"),
    TEXTAREA("Textarea", "多行文本"),
    INPUTNUMBER("InputNumber", "数字"),
    SWITCH("Switch", "开关"),
    CHECKBOX("Checkbox", "勾选框"),
    RADIOGROUP("RadioGroup", "单选"),
    SELECT("Select", "下拉");
    private final String code;
    private final String desc;

    /**
     * 根据当前枚举的name匹配
     */
    public static ConfigComponentEnum match(String val, ConfigComponentEnum def) {
        return Stream.of(values()).parallel().filter(item -> item.getCode().equals(val)).findAny().orElse(def);
    }

    public static ConfigComponentEnum get(String val) {
        return match(val, null);
    }

}
