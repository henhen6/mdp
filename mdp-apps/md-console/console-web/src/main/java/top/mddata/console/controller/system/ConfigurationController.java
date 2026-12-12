package top.mddata.console.controller.system;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import top.mddata.base.annotation.log.RequestLog;
import top.mddata.base.base.R;
import top.mddata.console.dto.system.ConfigValueUpdateDto;
import top.mddata.console.service.system.ConfigService;

import java.util.List;

/**
 * 配置中心 控制层。
 *
 * <p>面向可视化配置工作台：批量更新配置值。配置行的增删改查由
 * {@link ConfigController}（系统配置）负责，二者权限相互独立。
 *
 * @author henhen6
 * @since 2025/12/10
 */
@RestController
@Validated
@Tag(name = "配置中心")
@RequestMapping("/system/configuration")
@RequiredArgsConstructor
public class ConfigurationController {

    private final ConfigService configService;

    /**
     * 批量更新配置值。
     *
     * <p>仅更新 value，其余字段保持原值；service 层统一做归属校验并批量淘汰缓存；
     * 事务内任一失败即整体回滚。
     *
     * @param list 配置值列表
     * @return {@code true} 全部成功
     */
    @Operation(summary = "批量更新配置值", description = "配置中心按分组批量保存")
    @PostMapping("/batchUpdate")
    @RequestLog(value = "批量更新配置值", logType = RequestLog.LogType.UPDATE, request = false)
    public R<Boolean> batchUpdate(
            @Validated @RequestBody List<ConfigValueUpdateDto> list) {
        return R.success(configService.batchUpdateValue(list));
    }
}
