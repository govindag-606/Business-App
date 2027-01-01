package com.trading.app

import com.trading.app.entity.Firm
import com.trading.app.entity.UserCapability
import com.trading.app.repository.FirmRepository
import com.trading.app.repository.UserCapabilityRepository
import com.trading.app.repository.UserRepository
import com.trading.app.security.TenantContext
import com.trading.app.service.FirmUserService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.web.servlet.MockMvc

import static org.junit.jupiter.api.Assertions.*
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post

@SpringBootTest
@AutoConfigureMockMvc(addFilters = false)
class AdminFirmUserCapabilityTest {
    @Autowired MockMvc mvc
    @Autowired FirmRepository firms
    @Autowired UserRepository users
    @Autowired UserCapabilityRepository capabilities
    @Autowired FirmUserService service

    @AfterEach
    void clear() {
        TenantContext.clear()
        SecurityContextHolder.clearContext()
    }

    @Test
    void globalAdminSeesAndSavesViewerCapabilities() {
        def admin = users.findByUsername("admin").orElseThrow()
        admin.mustChangePassword = false
        admin = users.save(admin)
        SecurityContextHolder.context.authentication = new UsernamePasswordAuthenticationToken(
            "admin", "n/a", [new SimpleGrantedAuthority("ROLE_ADMIN")])
        def firm = firms.save(new Firm(name: "Capability Firm"))
        def viewer = service.create(admin, firm.id, "cap_viewer", "secret123", "FIRM_VIEWER", [])
        def firmAdmin = service.create(admin, firm.id, "cap_admin", "secret123", "FIRM_ADMIN", ["CAN_EXPORT"])
        TenantContext.setUserId(firm.id)
        capabilities.save(new UserCapability(userId: viewer.id, capability: "CAN_EXPORT", firmId: firm.id))
        TenantContext.clear()
        String base = "/admin/firms/${firm.id}/users"

        String html = mvc.perform(get("${base}/${viewer.id}/edit".toString())).andReturn().response.contentAsString
        assertTrue((html =~ /value="CAN_EXPORT"\s+checked/).find(), "granted capability must be ticked")

        def response = mvc.perform(post("${base}/${viewer.id}/update".toString())
            .param("role", "FIRM_VIEWER").param("capabilities", "CAN_IMPORT_BILL")).andReturn().response
        assertEquals(302, response.status)

        TenantContext.setUserId(firm.id)
        assertEquals(["CAN_IMPORT_BILL"], capabilities.findByUserId(viewer.id)*.capability)
        assertTrue(capabilities.findByUserId(firmAdmin.id).isEmpty())
    }
}
