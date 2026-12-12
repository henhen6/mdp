package top.mddata.console.dto.system;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;

/**
 * 系统配置可选值（配置中心的下拉/单选选项）。
 *
 * @author henhen6
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Accessors(chain = true)
@Schema(description = "系统配置可选值")
public class ConfigOptionDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @NotEmpty(message = "可选值显示名不能为空")
    @Schema(description = "显示名")
    private String label;

    @NotEmpty(message = "可选值不能为空")
    @Schema(description = "值")
    private String value;
}
