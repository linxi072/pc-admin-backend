package com.acme.scaffold.system.form.application;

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
}
