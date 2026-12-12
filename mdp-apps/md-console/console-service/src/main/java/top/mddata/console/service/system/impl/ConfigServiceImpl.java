package top.mddata.console.service.system.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.convert.Convert;
import cn.hutool.core.util.StrUtil;
import com.mybatisflex.core.paginate.Page;
import com.mybatisflex.core.query.QueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import top.mddata.base.cache.redis.CacheResult;
import top.mddata.base.model.cache.CacheKey;
import top.mddata.base.model.cache.CacheKeyBuilder;
import top.mddata.base.mvcflex.service.impl.SuperServiceImpl;
import top.mddata.base.mybatisflex.datascope.annotation.DataScope;
import top.mddata.base.util.ContextUtil;
import top.mddata.base.utils.ArgumentAssert;
import top.mddata.base.utils.CollHelper;
import top.mddata.common.cache.console.system.ConfigCacheKeyBuilder;
import top.mddata.common.cache.console.system.ConfigUniqKeyCacheKeyBuilder;
import top.mddata.common.enumeration.organization.OrgNatureEnum;
import top.mddata.common.enumeration.system.DataTypeEnum;
import top.mddata.console.dto.system.ConfigValueUpdateDto;
import top.mddata.console.entity.system.Config;
import top.mddata.console.mapper.system.ConfigMapper;
import top.mddata.console.service.system.ConfigService;
import top.mddata.console.vo.system.ConfigScopeVo;
import top.mddata.console.vo.system.ConfigVo;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 系统配置 服务层实现。
 *
 * @author henhen6
 * @since 2025-11-12 16:21:25
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class ConfigServiceImpl extends SuperServiceImpl<ConfigMapper, Config> implements ConfigService {
    @Override
    protected CacheKeyBuilder cacheKeyBuilder() {
        return new ConfigCacheKeyBuilder();
    }

    @Override
    protected Config updateBefore(Object updateDto) {
        Config sysParam = super.updateBefore(updateDto);
        Config old = this.getById(sysParam.getId());

        ArgumentAssert.notNull(old, "配置不存在");

        Long scopeOrgId = resolveScopeOrgId();
        // 归属校验：只允许操作自己范围内的配置，防止绕过分页限制直接改其他机构或全局的数据
        ArgumentAssert.isTrue(Objects.equals(old.getOrgId(), scopeOrgId), "无权操作该配置");
        // 下属公司配置来源于全局默认导入，参数标识不允许修改，避免破坏与默认配置的对应关系
        ArgumentAssert.isTrue(scopeOrgId == null || StrUtil.equals(old.getUniqKey(), sysParam.getUniqKey()), "参数标识不允许修改");

        sysParam.setOrgId(scopeOrgId);
        // 清理旧键（uniqKey 或 orgId 变更时旧键不再有用）与新键，防止读取旧值
        cacheOps.del(ConfigUniqKeyCacheKeyBuilder.builder(old.getUniqKey(), old.getOrgId()),
                ConfigUniqKeyCacheKeyBuilder.builder(sysParam.getUniqKey(), sysParam.getOrgId()));

        // 不同的机构下，参数可以重复，取值时，优先取当前机构的
        ArgumentAssert.isFalse(check(sysParam.getUniqKey(), sysParam.getOrgId(), sysParam.getId()), "参数标识不能重复");

        return sysParam;
    }

    @Override
    protected void updateAfter(Object update, Config entity) {
        cacheOps.del(ConfigUniqKeyCacheKeyBuilder.builder(entity.getUniqKey(), entity.getOrgId()));
    }

    /**
     * 配置中心批量更新配置值：仅允许修改 value，其余字段保持原值。
     * 批量查询 + 批量更新，避免循环查库；updateBatch 不走 updateBefore/updateAfter 钩子，
     * 更新后需批量淘汰机构维度与 id 维度缓存
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Boolean batchUpdateValue(List<ConfigValueUpdateDto> list) {
        if (CollUtil.isEmpty(list)) {
            return true;
        }
        // @Validated 对 List 泛型元素的校验注解不生效，这里兜底校验必填项
        for (ConfigValueUpdateDto dto : list) {
            ArgumentAssert.notNull(dto.getId(), "请填写参数ID");
            ArgumentAssert.notEmpty(dto.getValue(), "请填写参数值");
        }

        List<Long> ids = list.stream().map(ConfigValueUpdateDto::getId).distinct().toList();
        Map<Long, Config> oldMap = listByIds(ids).stream()
                .collect(Collectors.toMap(Config::getId, Function.identity()));
        ArgumentAssert.isTrue(oldMap.keySet().containsAll(ids), "部分配置不存在: " + ids);

        Long scopeOrgId = resolveScopeOrgId();
        // 归属校验：与单条 updateBefore 一致，只允许修改自己范围内的配置
        boolean allInScope = oldMap.values().stream()
                .allMatch(old -> Objects.equals(old.getOrgId(), scopeOrgId));
        ArgumentAssert.isTrue(allInScope, "无权操作该配置");

        Map<Long, ConfigValueUpdateDto> dtoMap = list.stream()
                .collect(Collectors.toMap(ConfigValueUpdateDto::getId, Function.identity(), (a, b) -> b));
        // 仅设置 id 与 value：updateBatch(ignoreNulls=true) 生成的 SQL 只更新 value 与审计字段
        List<Config> updateList = new ArrayList<>(ids.size());
        List<CacheKey> cacheKeys = new ArrayList<>(ids.size());
        for (Long id : ids) {
            Config old = oldMap.get(id);
            Config update = new Config();
            update.setId(id);
            update.setValue(dtoMap.get(id).getValue());
            updateList.add(update);
            cacheKeys.add(ConfigUniqKeyCacheKeyBuilder.builder(old.getUniqKey(), old.getOrgId()));
        }
        this.updateBatch(updateList, true);

        // 批量淘汰机构维度与 id 维度缓存，防止读到旧值
        cacheOps.del(cacheKeys);
        delCache(ids);
        return true;
    }

    @Override
    protected Config saveBefore(Object save) {
        Config sysParam = super.saveBefore(save);
        // 运营机构或总公司本人创建的是全局默认参数；下属公司的配置入口只有导入默认配置
        Long scopeOrgId = resolveScopeOrgId();
        ArgumentAssert.isTrue(scopeOrgId == null, "下属公司配置请通过导入默认配置生成");
        sysParam.setOrgId(scopeOrgId);

        ArgumentAssert.isFalse(check(sysParam.getUniqKey(), sysParam.getOrgId(), null), "参数标识不能重复");

        return sysParam;
    }

    @Override
    protected void saveAfter(Object save, Config entity) {
        cacheOps.del(ConfigUniqKeyCacheKeyBuilder.builder(entity.getUniqKey(), entity.getOrgId()));
    }


    @Override
    @Transactional(readOnly = true)
    public Boolean check(String uniqKey, Long orgId, Long id) {
        QueryWrapper wrapper = QueryWrapper.create();
        if (orgId == null) {
            wrapper.isNull(Config::getOrgId);
        } else {
            wrapper.eq(Config::getOrgId, orgId);
        }
        wrapper.eq(Config::getUniqKey, uniqKey);
        wrapper.ne(Config::getId, id);
        return this.count(wrapper) > 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean removeByIds(Collection<? extends Serializable> idList) {
        if (CollUtil.isEmpty(idList)) {
            return true;
        }
        List<Config> sysParams = listByIds(idList);
        if (CollUtil.isEmpty(sysParams)) {
            return true;
        }
        // 归属校验：有登录上下文时只允许删除自己范围内的配置；无上下文的内部调用跳过校验
        if (ContextUtil.getCurrentCompanyId() != null) {
            Long scopeOrgId = resolveScopeOrgId();
            boolean allInScope = sysParams.stream().allMatch(param -> Objects.equals(param.getOrgId(), scopeOrgId));
            ArgumentAssert.isTrue(allInScope, "无权操作该配置");
        }
        boolean flag = super.removeByIds(idList);

        // 清理机构维度的缓存键
        List<CacheKey> orgUniqKeyCacheKeys = sysParams.stream()
                .map(param -> ConfigUniqKeyCacheKeyBuilder.builder(param.getUniqKey(), param.getOrgId())).toList();
        cacheOps.del(orgUniqKeyCacheKeys);
        delCache(idList);
        return flag;
    }

    @Override
    @Transactional(readOnly = true)
    public Config getByUniqKey(String uniqKey) {
        // 兼容旧签名：按当前用户配置范围取值（运营/总公司查全局默认，下属公司机构优先回退全局）；无上下文时查全局默认
        return getByUniqKey(uniqKey, resolveScopeOrgId());
    }

    @Override
    @Transactional(readOnly = true)
    public Config getByUniqKey(String uniqKey, Long orgId) {
        // 机构优先，查不到回退全局默认参数
        Config config = getByUniqKeyAndOrg(uniqKey, orgId);
        if (config == null && orgId != null) {
            config = getByUniqKeyAndOrg(uniqKey, null);
        }
        return config;
    }

    /**
     * 按（参数标识, 机构id）精确查询，orgId 为 null 表示全局默认参数（org_id IS NULL）
     */
    private Config getByUniqKeyAndOrg(String uniqKey, Long orgId) {
        CacheKey key = ConfigUniqKeyCacheKeyBuilder.builder(uniqKey, orgId);
        CacheResult<Long> uniqKeyResult = cacheOps.get(key, k -> {
            QueryWrapper wrapper = new QueryWrapper().eq(Config::getUniqKey, uniqKey);
            if (orgId == null) {
                wrapper.isNull(Config::getOrgId);
            } else {
                wrapper.eq(Config::getOrgId, orgId);
            }
            Config param = this.getOne(wrapper);
            return param != null ? param.getId() : null;
        });
        Long id = Convert.toLong(uniqKeyResult.getValue());
        return this.getByIdCache(id);
    }


    @Override
    @Transactional(readOnly = true)
    public ConfigVo getConfig(String uniqKey) {
        return getConfig(resolveScopeOrgId(), uniqKey);
    }

    @Override
    @Transactional(readOnly = true)
    public ConfigVo getConfig(Long orgId, String uniqKey) {
        Config sysParam = getByUniqKey(uniqKey, orgId);
        return BeanUtil.toBean(sysParam, ConfigVo.class);
    }

    @Override
    @Transactional(readOnly = true)
    public Long getLong(String uniqKey, Long defaultValue) {
        return getLong(resolveScopeOrgId(), uniqKey, defaultValue);
    }

    @Override
    @Transactional(readOnly = true)
    public Long getLong(Long orgId, String uniqKey, Long defaultValue) {
        Config sysParam = getByUniqKey(uniqKey, orgId);
        if (sysParam == null) {
            return defaultValue;
        }
        ArgumentAssert.isTrue(DataTypeEnum.INTEGER.eq(sysParam.getDataType()), "系统参数[{}]不是[{}]", uniqKey, DataTypeEnum.INTEGER.getDesc());

        return Convert.toLong(sysParam.getValue(), defaultValue);
    }

    @Override
    @Transactional(readOnly = true)
    public Integer getInteger(String uniqKey, Integer defaultValue) {
        return getInteger(resolveScopeOrgId(), uniqKey, defaultValue);
    }

    @Override
    @Transactional(readOnly = true)
    public Integer getInteger(Long orgId, String uniqKey, Integer defaultValue) {
        Config sysParam = getByUniqKey(uniqKey, orgId);
        if (sysParam == null) {
            return defaultValue;
        }
        ArgumentAssert.isTrue(DataTypeEnum.INTEGER.eq(sysParam.getDataType()), "系统参数[{}]不是[{}]", uniqKey, DataTypeEnum.INTEGER.getDesc());

        return Convert.toInt(sysParam.getValue(), defaultValue);
    }

    @Override
    @Transactional(readOnly = true)
    public String getString(String uniqKey, String defaultValue) {
        return getString(resolveScopeOrgId(), uniqKey, defaultValue);
    }

    @Override
    @Transactional(readOnly = true)
    public String getString(Long orgId, String uniqKey, String defaultValue) {
        Config sysParam = getByUniqKey(uniqKey, orgId);
        if (sysParam == null) {
            return defaultValue;
        }
        ArgumentAssert.isTrue(DataTypeEnum.STRING.eq(sysParam.getDataType()), "系统参数[{}]不是[{}]", uniqKey, DataTypeEnum.STRING.getDesc());

        return Convert.toStr(sysParam.getValue(), defaultValue);
    }

    @Override
    @Transactional(readOnly = true)
    public Boolean getBoolean(String uniqKey, Boolean defaultValue) {
        return getBoolean(resolveScopeOrgId(), uniqKey, defaultValue);
    }

    @Override
    @Transactional(readOnly = true)
    public Boolean getBoolean(Long orgId, String uniqKey, Boolean defaultValue) {
        Config sysParam = getByUniqKey(uniqKey, orgId);
        if (sysParam == null) {
            return defaultValue;
        }
        ArgumentAssert.isTrue(DataTypeEnum.BOOLEAN.eq(sysParam.getDataType()), "系统参数[{}]不是[{}]", uniqKey, DataTypeEnum.BOOLEAN.getDesc());

        return Convert.toBool(sysParam.getValue(), defaultValue);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, ConfigVo> findConfigByUniqKey(List<String> uniqKeys) {
        if (CollUtil.isEmpty(uniqKeys)) {
            return Collections.emptyMap();
        }
        List<ConfigVo> sysParamVos = super.listAs(QueryWrapper.create().in(Config::getUniqKey, uniqKeys).isNull(Config::getOrgId).eq(Config::getState, true), ConfigVo.class);

        return CollHelper.buildMap(sysParamVos, ConfigVo::getUniqKey, item -> item);
    }

    /**
     * 带数据权限的查询配置列表
     * <p>
     * 此方法标注了 @DataScope 注解，拦截器会自动根据当前用户的数据权限过滤 SQL。
     * 当对应菜单未启用数据权限时，注解不生效（放行），符合"埋点≠启用"语义。
     * </p>
     *
     * @param queryWrapper 查询条件
     * @return 配置列表（已根据当前用户的数据权限过滤）
     */
    @Override
    @DataScope(code = "console:system:config", orgColumn = "org_id")
    @Transactional(readOnly = true)
    public List<Config> listWithPermission(QueryWrapper queryWrapper) {
        return getMapper().selectListByQuery(queryWrapper);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<ConfigVo> pageByOrgScope(Page<ConfigVo> page, QueryWrapper queryWrapper) {
        applyScopeCondition(queryWrapper);
        return pageAs(page, queryWrapper, ConfigVo.class);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<ConfigVo> defaultPage(Page<ConfigVo> page, QueryWrapper queryWrapper) {
        queryWrapper.isNull(Config::getOrgId);
        return pageAs(page, queryWrapper, ConfigVo.class);
    }

    @Override
    @Transactional(readOnly = true)
    public ConfigScopeVo getScope() {
        Long scopeOrgId = resolveScopeOrgId();
        return new ConfigScopeVo().setGlobal(scopeOrgId == null).setOrgId(scopeOrgId);
    }



    @Override
    @Transactional(readOnly = true)
    public Boolean checkInScope(String uniqKey, Long id) {
        return check(uniqKey, resolveScopeOrgId(), id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long importFromDefault(List<Long> ids) {
        ArgumentAssert.notEmpty(ids, "请选择要导入的配置");
        Long scopeOrgId = resolveScopeOrgId();
        ArgumentAssert.notNull(scopeOrgId, "当前账号为全局配置管理范围，无需导入");

        List<Config> defaults = listByIds(ids).stream()
                // 只允许复制全局默认配置，防止携带其他机构的id越权复制
                .filter(param -> param.getOrgId() == null).toList();
        if (CollUtil.isEmpty(defaults)) {
            return 0L;
        }
        List<String> uniqKeys = defaults.stream().map(Config::getUniqKey).toList();
        Set<String> existingKeys = listAs(QueryWrapper.create().eq(Config::getOrgId, scopeOrgId).in(Config::getUniqKey, uniqKeys), Config.class)
                .stream().map(Config::getUniqKey).collect(Collectors.toSet());

        List<Config> newConfigs = defaults.stream()
                .filter(param -> !existingKeys.contains(param.getUniqKey()))
                .map(source -> copyForOrg(source, scopeOrgId)).toList();
        if (CollUtil.isEmpty(newConfigs)) {
            return 0L;
        }
        // saveBatch 不走 saveBefore/saveAfter 钩子，审计字段在 copyForOrg 中手动填充
        saveBatch(newConfigs, newConfigs.size());
        // 清理本公司维度的缓存占位，让新配置立即可读
        List<CacheKey> cacheKeys = newConfigs.stream()
                .map(param -> ConfigUniqKeyCacheKeyBuilder.builder(param.getUniqKey(), scopeOrgId)).toList();
        cacheOps.del(cacheKeys);
        return (long) newConfigs.size();
    }

    /**
     * 解析当前用户的配置范围机构id。
     * 运营机构或总公司本人（性质1且当前公司即顶级公司）返回 null 表示全局范围；
     * 下属公司返回当前公司id；无登录上下文（后台任务、内部调用）返回 null，按全局默认处理
     */
    private Long resolveScopeOrgId() {
        Long companyId = ContextUtil.getCurrentCompanyId();
        if (companyId == null) {
            return null;
        }
        // 公司性质冗余在登录上下文（TokenContextFilter 设置），当前公司id等于顶级公司id即总公司本人
        Integer companyNature = ContextUtil.getCurrentCompanyNature();
        boolean global = OrgNatureEnum.OPERATIONS.eq(companyNature)
                         || (OrgNatureEnum.HEAD_COMPANY.eq(companyNature) && companyId.equals(ContextUtil.getCurrentTopCompanyId()));
        return global ? null : companyId;
    }

    /**
     * 为查询条件追加配置范围过滤：全局范围查 org_id 为空，下属公司查 org_id = 当前公司id
     */
    private void applyScopeCondition(QueryWrapper queryWrapper) {
        Long scopeOrgId = resolveScopeOrgId();
        if (scopeOrgId == null) {
            queryWrapper.isNull(Config::getOrgId);
        } else {
            queryWrapper.eq(Config::getOrgId, scopeOrgId);
        }
    }

    /**
     * 复制全局默认配置为本机构配置，主键与审计字段重新填充
     */
    private Config copyForOrg(Config source, Long scopeOrgId) {
        Config copy = BeanUtil.toBean(source, Config.class);
        copy.setId(null);
        copy.setOrgId(scopeOrgId);
        copy.setCreatedBy(ContextUtil.getUserId());
        copy.setCreatedAt(LocalDateTime.now());
        copy.setUpdatedBy(null);
        copy.setUpdatedAt(null);
        copy.setDeletedBy(null);
        copy.setDeletedAt(null);
        return copy;
    }
}
