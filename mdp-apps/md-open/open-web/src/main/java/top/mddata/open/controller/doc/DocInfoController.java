package top.mddata.open.controller.doc;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import top.mddata.base.annotation.log.RequestLog;
import top.mddata.base.base.R;
import top.mddata.base.mvcflex.controller.SuperController;
import top.mddata.common.dto.IdDto;
import top.mddata.open.entity.admin.DocInfo;
import top.mddata.open.service.doc.DocInfoService;
import top.mddata.open.vo.admin.DocInfoVo;

import java.util.List;

/**
 * 文档信息 控制层。
 *
 * @author henhen6
 * @since 2025-11-20 16:31:25
 */
@RestController
@Validated
@Tag(name = "文档信息")
@RequestMapping("/admin/docInfo")
@RequiredArgsConstructor
public class DocInfoController extends SuperController<DocInfoService, DocInfo> {
    /**
     * 按树结构查询
     *
     * @param docGroupId 文档分组ID
     * @return 查询结果
     */
    @Operation(summary = "按树结构查询", description = "按树结构查询")
    @PostMapping("/tree")
    @RequestLog(value = "按树结构查询", logType = RequestLog.LogType.QUERY)
    public R<List<DocInfoVo>> tree(@RequestParam Long docGroupId) {
        return R.success(superService.tree(docGroupId, null));
    }


    @Operation(summary = "修改文档状态", description = "修改文档状态")
    @PostMapping("updatePublish")
    @RequestLog(value = "修改文档状态", logType = RequestLog.LogType.UPDATE)
    public R<Boolean> updatePublish(@RequestParam Long id, @RequestParam Integer publish) {
        return R.success(superService.updatePublish(id, publish));
    }

    @Operation(summary = "同步所有文档", description = "同步所有文档")
    @PostMapping("syncAllDoc")
    @RequestLog(value = "同步所有文档", logType = RequestLog.LogType.OTHER)
    public R<Boolean> syncAllDoc(@Validated @RequestBody IdDto param) {
        superService.syncAllDoc(param.getId());
        return R.success();
    }

    @Operation(summary = "同步文档", description = "同步文档")
    @PostMapping("syncDoc")
    @RequestLog(value = "同步文档", logType = RequestLog.LogType.OTHER)
    public R<Boolean> syncDoc(@Validated @RequestBody IdDto param) {
        superService.syncDoc(param.getId());
        return R.success();
    }

    @Operation(summary = "批量删除", description = "根据主键批量删除文档")
    @PostMapping("/delete")
    @RequestLog(value = "'删除:' + #ids", logType = RequestLog.LogType.DELETE)
    public R<Boolean> delete(@RequestBody List<Long> ids) {
        return R.success(superService.removeByIds(ids));
    }
}
