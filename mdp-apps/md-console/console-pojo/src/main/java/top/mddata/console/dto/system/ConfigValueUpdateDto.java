package top.mddata.console.dto.system;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import top.mddata.base.base.entity.BaseEntity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;

/**
 * 配置中心批量更新配置值 DTO（仅更新值，配置行由系统配置页管理）。
 *
 * @author henhen6
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Accessors(chain = true)
@Schema(description = "配置值批量更新")
public class ConfigValueUpdateDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @NotNull(message = "请填写参数ID", groups = BaseEntity.Update.class)
    @Schema(description = "参数ID")
    private Long id;

    @NotEmpty(message = "请填写参数值")
    @Size(max = 5120, message = "参数值长度不能超过{max}")
    @Schema(description = "参数值")
    private String value;
}
