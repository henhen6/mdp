package top.mddata.console.service.system;

import com.mybatisflex.core.paginate.Page;
import com.mybatisflex.core.query.QueryWrapper;
import top.mddata.base.mvcflex.service.SuperService;
import top.mddata.console.dto.system.ConfigValueUpdateDto;
import top.mddata.console.entity.system.Config;
import top.mddata.console.vo.system.ConfigScopeVo;
import top.mddata.console.vo.system.ConfigVo;

import java.util.List;
import java.util.Map;

/**
 * 系统配置 服务层。
 *
 * @author henhen6
 * @since 2025-11-12 16:21:25
 */
public interface ConfigService extends SuperService<Config> {
    /**
     * 检查参数标识是否重复
     *
     * @param uniqKey 标识
     * @param orgId   组织id
     * @param id      参数id
     * @return true 表示已存在；false 表示不存在
     */
    Boolean check(String uniqKey, Long orgId, Long id);

    /**
     * 根据参数标识，查询系统参数（优先取当前机构配置，取不到回退全局默认参数）
     *
     * @param uniqKey 参数标识
     * @return 系统参数
     */
    Config getByUniqKey(String uniqKey);

    /**
     * 根据参数标识和机构id，查询系统参数（机构优先，查不到回退全局默认参数）
     *
     * @param uniqKey 参数标识
     * @param orgId   机构id，为空时只查全局默认配置
     * @return 系统参数
     */
    Config getByUniqKey(String uniqKey, Long orgId);

    /**
     * 根据参数标识，查询系统参数VO
     *
     * @param uniqKey 参数标识
     * @return 系统参数
     */
    ConfigVo getConfig(String uniqKey);

    /**
     * 根据机构id和参数标识，查询系统参数VO（机构优先，查不到回退全局默认参数）
     *
     * @param orgId   机构id，为空时只查全局默认配置
     * @param uniqKey 参数标识
     * @return 系统参数
     */
    ConfigVo getConfig(Long orgId, String uniqKey);

    /**
     * 根据参数标识，查询长整型系统参数（优先取当前机构配置，取不到回退全局默认参数）
     *
     * @param uniqKey      参数标识
     * @param defaultValue 默认值
     * @return 参数值
     */
    Long getLong(String uniqKey, Long defaultValue);

    /**
     * 根据机构id和参数标识，查询长整型系统参数（机构优先，查不到回退全局默认参数）
     *
     * @param orgId        机构id，为空时只查全局默认配置
     * @param uniqKey      参数标识
     * @param defaultValue 默认值
     * @return 参数值
     */
    Long getLong(Long orgId, String uniqKey, Long defaultValue);

    /**
     * 根据参数标识，查询整型系统参数（优先取当前机构配置，取不到回退全局默认参数）
     *
     * @param uniqKey      参数标识
     * @param defaultValue 默认值
     * @return 参数值
     */
    Integer getInteger(String uniqKey, Integer defaultValue);

    /**
     * 根据机构id和参数标识，查询整型系统参数（机构优先，查不到回退全局默认参数）
     *
     * @param orgId        机构id，为空时只查全局默认配置
     * @param uniqKey      参数标识
     * @param defaultValue 默认值
     * @return 参数值
     */
    Integer getInteger(Long orgId, String uniqKey, Integer defaultValue);

    /**
     * 根据参数标识，查询字符型系统参数（优先取当前机构配置，取不到回退全局默认参数）
     *
     * @param uniqKey      参数标识
     * @param defaultValue 默认值
     * @return 参数值
     */
    String getString(String uniqKey, String defaultValue);

    /**
     * 根据机构id和参数标识，查询字符型系统参数（机构优先，查不到回退全局默认参数）
     *
     * @param orgId        机构id，为空时只查全局默认配置
     * @param uniqKey      参数标识
     * @param defaultValue 默认值
     * @return 参数值
     */
    String getString(Long orgId, String uniqKey, String defaultValue);

    /**
     * 根据参数标识，查询布尔型系统参数（优先取当前机构配置，取不到回退全局默认参数）
     *
     * @param uniqKey      参数标识
     * @param defaultValue 默认值
     * @return 参数值
     */
    Boolean getBoolean(String uniqKey, Boolean defaultValue);

    /**
     * 根据机构id和参数标识，查询布尔型系统参数（机构优先，查不到回退全局默认参数）
     *
     * @param orgId        机构id，为空时只查全局默认配置
     * @param uniqKey      参数标识
     * @param defaultValue 默认值
     * @return 参数值
     */
    Boolean getBoolean(Long orgId, String uniqKey, Boolean defaultValue);

    /**
     * 根据参数标识，查询参数
     *
     * @param uniqKeys 参数标识
     * @return 参数
     */
    Map<String, ConfigVo> findConfigByUniqKey(List<String> uniqKeys);

    /**
     * 带数据权限的查询配置列表
     *
     * @param queryWrapper 查询条件
     * @return 配置列表（已根据当前用户的数据权限过滤）
     */
    List<Config> listWithPermission(QueryWrapper queryWrapper);

    /**
     * 按当前用户配置范围分页查询（运营/总公司本人查 org_id 为空的全局默认，其他公司查本公司配置）
     *
     * @param page         分页对象
     * @param queryWrapper 查询条件
     * @return 分页数据
     */
    Page<ConfigVo> pageByOrgScope(Page<ConfigVo> page, QueryWrapper queryWrapper);

    /**
     * 分页查询全局默认配置（org_id 为空），供下属公司导入
     *
     * @param page         分页对象
     * @param queryWrapper 查询条件
     * @return 分页数据
     */
    Page<ConfigVo> defaultPage(Page<ConfigVo> page, QueryWrapper queryWrapper);

    /**
     * 查询当前用户的配置管理范围
     *
     * @return 范围信息
     */
    /**
     * 配置中心批量更新配置值（仅更新 value，配置行由系统配置页管理）
     *
     * @param list 配置值列表
     * @return 是否全部成功
     */
    Boolean batchUpdateValue(List<ConfigValueUpdateDto> list);

    ConfigScopeVo getScope();

    /**
     * 检查参数标识在当前用户配置范围内是否重复
     *
     * @param uniqKey 参数标识
     * @param id      参数id（更新时排除自身）
     * @return true 表示已存在；false 表示不存在
     */
    Boolean checkInScope(String uniqKey, Long id);

    /**
     * 将全局默认配置复制为本机构配置，本公司已存在同参数标识的自动跳过
     *
     * @param ids 全局默认配置id列表
     * @return 实际导入数量
     */
    Long importFromDefault(List<Long> ids);
}
