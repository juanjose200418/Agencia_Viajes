package com.example.controller

import com.example.service.AgentUsage
import com.example.service.AgentUsageRecorder
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/admin/ai/diagnostics")
class AiDiagnosticsController(private val usageRecorder: AgentUsageRecorder) {
    @GetMapping
    @PreAuthorize("hasAuthority('SUPER_ADMIN')")
    fun history(): List<AgentUsage> = usageRecorder.history()
}
