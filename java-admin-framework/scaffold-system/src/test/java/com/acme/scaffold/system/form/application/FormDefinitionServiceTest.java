package com.acme.scaffold.system.form.application;

import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.common.tenant.TenantContext;
import com.acme.scaffold.system.form.domain.model.FormDefinitionDO;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FormDefinitionServiceTest {

    @Test
    @SuppressWarnings("unchecked")
    void enabledByCodeCacheMustBeIsolatedByTenant() throws Exception {
        FormDefinitionService service = new FormDefinitionService(null);
        FormDefinitionDO tenantOne = new FormDefinitionDO();
        tenantOne.setId(1L);
        tenantOne.setFormCode("leave");
        tenantOne.setFormName("租户1表单");
        tenantOne.setSchemaJson("{\"version\":1,\"fields\":[{\"key\":\"name\",\"label\":\"姓名\",\"type\":\"INPUT\"}]}");
        tenantOne.setEnabled(1);

        Field field = FormDefinitionService.class.getDeclaredField("codeCache");
        field.setAccessible(true);
        Map<String, FormDefinitionDO> cache = (Map<String, FormDefinitionDO>) field.get(service);
        cache.put("1:leave", tenantOne);

        TenantContext.runWith(1L, false, () ->
                assertEquals("租户1表单", service.getEnabledByCode("leave").formName()));
        // 租户 2 不得命中租户 1 的缓存；此处 dsl 为 null，缓存未命中会进入回源路径
        assertThrows(NullPointerException.class,
                () -> TenantContext.runWith(2L, false, () -> service.getEnabledByCode("leave")));
        // 跨租户旁路同样不得使用租户缓存
        TenantContext.set(new TenantContext.TenantScope(1L, true, true));
        try {
            assertThrows(NullPointerException.class, () -> service.getEnabledByCode("leave"));
        } finally {
            TenantContext.clear();
        }
        assertTrue(cache.containsKey("1:leave"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void enabledByCodeMustRejectInvalidCachedSchema() throws Exception {
        FormDefinitionService service = new FormDefinitionService(null);
        FormDefinitionDO bad = new FormDefinitionDO();
        bad.setId(2L);
        bad.setFormCode("broken");
        bad.setFormName("非法表单");
        bad.setSchemaJson("{\"version\":99,\"fields\":[]}");
        bad.setEnabled(1);

        Field field = FormDefinitionService.class.getDeclaredField("codeCache");
        field.setAccessible(true);
        Map<String, FormDefinitionDO> cache = (Map<String, FormDefinitionDO>) field.get(service);
        cache.put("1:broken", bad);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> TenantContext.runWith(1L, false, () -> service.getEnabledByCode("broken")));
        assertEquals(CommonErrorCode.VALIDATION_ERROR, ex.getErrorCode());
        assertTrue(cache.isEmpty(), "非法定义不得继续留在缓存中");
    }
}
