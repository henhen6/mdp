package top.mddata.console.vo.system;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;

/**
 * 系统配置管理范围 VO。
 * 用于前端区分配置管理能力：全局范围可管理全局默认配置（uniqKey 可修改），
 * 机构范围只能管理本公司配置（uniqKey 不可修改，通过导入默认配置生成）
 *
 * @author henhen6
 * @since 2026/12/10
 */
@Data
@Accessors(chain = true)
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "系统配置管理范围")
public class ConfigScopeVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 是否全局管理范围（运营机构或总公司本人）
     */
    @Schema(description = "是否全局管理范围")
    private Boolean global;

    /**
     * 机构范围的机构id，全局范围时为空
     */
    @Schema(description = "机构id，全局范围为空")
    private Long orgId;
}
