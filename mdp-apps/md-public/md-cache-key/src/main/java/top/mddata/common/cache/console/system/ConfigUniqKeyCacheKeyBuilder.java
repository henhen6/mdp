package top.mddata.common.cache.console.system;

import top.mddata.base.model.cache.CacheKey;
import top.mddata.base.model.cache.CacheKeyBuilder;
import top.mddata.common.cache.CacheKeyTable;

/**
 * 系统参数缓存
 * 根据 参数的uniqKey + 机构id 缓存 参数的id
 *
 * key: SYS_PARAM:uniqKey:{uniqKey}:{orgId}，orgId 段固定为 default 表示全局默认参数
 * value: id
 *
 * @author henhen6
 * @since 2025/8/6 23:55
 */
public class ConfigUniqKeyCacheKeyBuilder implements CacheKeyBuilder {

    /** 全局默认参数的 orgId 段占位值 */
    private static final String DEFAULT_ORG_SEGMENT = "default";

    /**
     * 构造器
     * @param uniqKey 参数标识
     * @param orgId   机构id，null 表示全局默认参数
     * @return key
     */
    public static CacheKey builder(String uniqKey, Long orgId) {
        return new ConfigUniqKeyCacheKeyBuilder().key(uniqKey, orgId == null ? DEFAULT_ORG_SEGMENT : orgId);
    }


    @Override
    public String getTable() {
        return CacheKeyTable.Console.PARAM;
    }

    @Override
    public String getField() {
        return "uniqKey";
    }
}
