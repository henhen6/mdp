package top.mddata.console.entity.system.base;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.experimental.Accessors;
import com.mybatisflex.annotation.Column;
import com.mybatisflex.core.handler.Fastjson2TypeHandler;
import top.mddata.base.base.entity.SuperEntity;
import top.mddata.console.dto.system.ConfigOptionDto;

import java.util.List;

import java.io.Serial;
import java.io.Serializable;

/**
 * 系统配置实体类。
 *
 * @author henhen6
 * @since 2025-11-12 16:21:25
 */
@Data
@Builder
@Accessors(chain = true)
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(callSuper = true)
public class ConfigBase extends SuperEntity<Long> implements Serializable {
    /** 表名称 */
    public static final String TABLE_NAME = "mdc_config";

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 参数分组
     */
    private String configGroup;

    /**
     * 参数标识
     */
    private String uniqKey;

    /**
     * 参数名称
     */
    private String name;

    /**
     * 参数值
     */
    private String value;

    /**
     * 数据类型
     * [1-字符串 2-整型 3-布尔]
     */
    private String dataType;

    /**
     * 输入组件
     * [Input-单行文本 Textarea-多行文本 InputNumber-数字 Switch-开关 Checkbox-勾选框 RadioGroup-单选 Select-下拉]
     * 为空时按数据类型默认：1-Input 2-InputNumber 3-RadioGroup
     */
    private String component;

    /**
     * 可选值（JSON 数组）
     * [{"label":"显示名","value":"值"}] 组件为 RadioGroup/Select 时使用
     */
    @Column(typeHandler = Fastjson2TypeHandler.class)
    private List<ConfigOptionDto> options;

    /**
     * 状态
     * [1-启用 0-禁用]
     */
    private Boolean state;

    /**
     * 配置说明（配置中心 description 位置展示）
     */
    private String description;

    /**
     * 备注
     */
    private String remark;

    /**
     * 所属组织
     */
    private Long orgId;

    /**
     * 删除标识
     */
    private Long deletedAt;

    /**
     * 删除用户
     */
    private Long deletedBy;

}
