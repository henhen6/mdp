package top.mddata.open.controller.doc;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import top.mddata.open.service.doc.DocInfoService;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

/** 接口文档删除端点的路由契约。 */
class DocInfoControllerTest {

    private final DocInfoService docInfoService = mock(DocInfoService.class);
    private final DocInfoController controller = new DocInfoController();
    private final MockMvc mockMvc = standaloneSetup(controller).build();

    DocInfoControllerTest() {
        // 父类通过字段注入获取服务层，脱离容器构造时需手动赋值
        ReflectionTestUtils.setField(controller, "superService", docInfoService);
    }

    @Test
    void 批量删除应把前端传入的字符串id转为长整数后交给服务层() throws Exception {
        when(docInfoService.removeByIds(List.of(11L, 22L))).thenReturn(true);

        mockMvc.perform(post("/admin/docInfo/delete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[\"11\",\"22\"]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(true));

        verify(docInfoService).removeByIds(List.of(11L, 22L));
    }
}
