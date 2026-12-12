package top.mddata.console.dto.system;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.Accessors;
import top.mddata.base.base.entity.BaseEntity;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

/**
 * 系统配置 DTO（写入方法入参）。
 *
 * @author henhen6
 * @since 2025-11-12 16:21:25
 */
@Accessors(chain = true)
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "系统配置")
public class ConfigDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 参数ID
     */
    @NotNull(message = "请填写参数ID", groups = BaseEntity.Update.class)
    @Schema(description = "参数ID")
    private Long id;

    /**
     * 参数分组
     */
    @Size(max = 100, message = "参数分组长度不能超过{max}")
    @Schema(description = "参数分组")
    private String configGroup;

    /**
     * 参数标识
     */
    @NotEmpty(message = "请填写参数标识")
    @Size(max = 255, message = "参数标识长度不能超过{max}")
    @Schema(description = "参数标识")
    private String uniqKey;

    /**
     * 参数名称
     */
    @NotEmpty(message = "请填写参数名称")
    @Size(max = 255, message = "参数名称长度不能超过{max}")
    @Schema(description = "参数名称")
    private String name;

    /**
     * 参数值
     */
    @NotEmpty(message = "请填写参数值")
    @Size(max = 5120, message = "参数值长度不能超过{max}")
    @Schema(description = "参数值")
    private String value;

    /**
     * 数据类型
     * [1-字符串 2-整型 3-布尔]
     */
    @NotEmpty(message = "请填写数据类型")
    @Size(max = 1, message = "数据类型长度不能超过{max}")
    @Schema(description = "数据类型")
    private String dataType;

    /**
     * 输入组件
     * [Input/Textarea/InputNumber/Switch/Checkbox/RadioGroup/Select]
     * 为空时按数据类型默认：1-Input 2-InputNumber 3-RadioGroup；Switch/Checkbox 仅布尔类型可用
     */
    @Schema(description = "输入组件")
    private String component;

    /**
     * 可选值（JSON 数组）
     * [{"label":"显示名","value":"值"}] 组件为 RadioGroup/Select 时必填且至少 1 项
     */
    @Schema(description = "可选值")
    private List<ConfigOptionDto> options;

    /**
     * 状态
     * [1-启用 0-禁用]
     */
    @Schema(description = "状态")
    private Boolean state;

    /**
     * 配置说明（配置中心 description 位置展示）
     */
    @Size(max = 512, message = "配置说明长度不能超过{max}")
    @Schema(description = "配置说明")
    private String description;

    /**
     * 备注
     */
    @Size(max = 255, message = "备注长度不能超过{max}")
    @Schema(description = "备注")
    private String remark;

    /**
     * 所属组织
     */
    @Schema(description = "所属组织")
    private Long orgId;

}
