package top.mddata.console.controller.system;

import cn.hutool.core.bean.BeanUtil;
import com.mybatisflex.core.paginate.Page;
import com.mybatisflex.core.query.QueryWrapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import top.mddata.base.annotation.log.RequestLog;
import top.mddata.base.base.R;
import top.mddata.base.base.entity.BaseEntity;
import top.mddata.base.mvcflex.controller.SuperController;
import top.mddata.base.mvcflex.request.PageParams;
import top.mddata.base.mvcflex.utils.WrapperUtil;
import top.mddata.console.dto.system.ConfigDto;
import top.mddata.console.entity.system.Config;
import top.mddata.console.query.system.ConfigQuery;
import top.mddata.console.service.system.ConfigService;
import top.mddata.console.vo.system.ConfigScopeVo;
import top.mddata.console.vo.system.ConfigVo;

import java.util.List;

/**
 * 系统配置 控制层。
 *
 * @author henhen6
 * @since 2025-11-12 20:06:39
 */
@RestController
@Validated
@Tag(name = "系统配置")
@RequestMapping("/system/config")
@RequiredArgsConstructor
public class ConfigController extends SuperController<ConfigService, Config> {
    private final ConfigService configService;

    /**
     * 添加系统配置。
     *
     * @param dto 系统配置
     * @return {@code true} 添加成功，{@code false} 添加失败
     */
    @PostMapping("/save")
    @Operation(summary = "新增", description = "保存系统配置")
    @RequestLog(value = "新增", logType = RequestLog.LogType.ADD, request = false)
    public R<Long> save(@Validated @RequestBody ConfigDto dto) {
        return R.success(superService.saveDto(dto).getId());
    }

    /**
     * 根据主键删除系统配置。
     *
     * @param ids 主键
     * @return {@code true} 删除成功，{@code false} 删除失败
     */
    @PostMapping("/delete")
    @Operation(summary = "删除", description = "根据主键删除系统配置")
    @RequestLog(value = "'删除:' + #ids", logType = RequestLog.LogType.DELETE)
    public R<Boolean> delete(@RequestBody List<Long> ids) {
        return R.success(superService.removeByIds(ids));
    }

    /**
     * 根据主键更新系统配置。
     *
     * @param dto 系统配置
     * @return {@code true} 更新成功，{@code false} 更新失败
     */
    @PostMapping("/update")
    @Operation(summary = "修改", description = "根据主键更新系统配置")
    @RequestLog(value = "修改", logType = RequestLog.LogType.UPDATE, request = false)
    public R<Long> update(@Validated(BaseEntity.Update.class) @RequestBody ConfigDto dto) {
        return R.success(superService.updateDtoById(dto).getId());
    }

    /**
     * 分页查询系统配置。
     * <p>
     * 按当前用户配置范围过滤：运营机构或总公司本人查 org_id 为空的全局默认配置，
     * 其他公司查 org_id 等于当前公司id 的配置。
     *
     * @param params 分页对象
     * @return 分页对象
     */
    @PostMapping("/page")
    @Operation(summary = "分页列表查询", description = "分页查询系统配置")
    @RequestLog(value = "'分页列表查询:第' + #params?.current + '页, 显示' + #params?.size + '行'", logType = RequestLog.LogType.QUERY, response = false)
    public R<Page<ConfigVo>> page(@RequestBody @Validated PageParams<ConfigQuery> params) {
        Page<ConfigVo> page = Page.of(params.getCurrent(), params.getSize());
        Config entity = BeanUtil.toBean(params.getModel(), Config.class);
        QueryWrapper wrapper = QueryWrapper.create(entity, WrapperUtil.buildOperators(entity.getClass()));
        WrapperUtil.buildWrapperByExtra(wrapper, params.getModel(), entity.getClass());
        WrapperUtil.buildWrapperByOrder(wrapper, params, entity.getClass());
        return R.success(configService.pageByOrgScope(page, wrapper));
    }

    /**
     * 检查参数标识在当前范围内是否重复
     * @param uniqKey 标识
     * @param id 参数id
     * @return
     */
    @PostMapping("/check")
    @Operation(summary = "检查参数标识是否重复", description = "检查参数标识是否重复")
    @RequestLog(value = "检查参数标识是否重复", logType = RequestLog.LogType.QUERY)
    public R<Boolean> check(@RequestParam String uniqKey, @RequestParam(required = false) Long id) {
        return R.success(configService.checkInScope(uniqKey, id));
    }

    /**
     * 查询当前用户的配置管理范围。
     * global=true 表示运营机构或总公司本人（可管理全局默认配置，uniqKey 可修改）；
     * global=false 表示下属公司（只能管理本公司配置，uniqKey 不可修改）
     *
     * @return 范围信息
     */
    @GetMapping("/getScope")
    @Operation(summary = "查询配置范围", description = "查询当前用户的配置管理范围")
    public R<ConfigScopeVo> getScope() {
        return R.success(configService.getScope());
    }

    /**
     * 分页查询全局默认配置（org_id 为空），供下属公司勾选导入
     *
     * @param params 分页对象
     * @return 分页对象
     */
    @PostMapping("/defaultPage")
    @Operation(summary = "分页查询默认配置", description = "分页查询全局默认配置，供下属公司导入")
    @RequestLog(value = "'分页查询默认配置:第' + #params?.current + '页'", logType = RequestLog.LogType.QUERY, response = false)
    public R<Page<ConfigVo>> defaultPage(@RequestBody @Validated PageParams<ConfigQuery> params) {
        Page<ConfigVo> page = Page.of(params.getCurrent(), params.getSize());
        Config entity = BeanUtil.toBean(params.getModel(), Config.class);
        QueryWrapper wrapper = QueryWrapper.create(entity, WrapperUtil.buildOperators(entity.getClass()));
        WrapperUtil.buildWrapperByExtra(wrapper, params.getModel(), entity.getClass());
        WrapperUtil.buildWrapperByOrder(wrapper, params, entity.getClass());
        return R.success(configService.defaultPage(page, wrapper));
    }

    /**
     * 导入全局默认配置为本机构配置，已存在同参数标识的自动跳过
     *
     * @param ids 全局默认配置id列表
     * @return 实际导入数量
     */
    @PostMapping("/importFromDefault")
    @Operation(summary = "导入默认配置", description = "将勾选的全局默认配置复制为本机构配置")
    @RequestLog(value = "'导入默认配置:' + #ids?.size() + '条'", logType = RequestLog.LogType.ADD)
    public R<Long> importFromDefault(@RequestBody List<Long> ids) {
        return R.success(configService.importFromDefault(ids));
    }

}
