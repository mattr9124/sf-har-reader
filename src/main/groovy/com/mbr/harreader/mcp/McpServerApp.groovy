package com.mbr.harreader.mcp

import org.springframework.ai.tool.ToolCallbackProvider
import org.springframework.ai.tool.method.MethodToolCallbackProvider
import org.springframework.boot.SpringApplication
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.context.annotation.Bean

@SpringBootApplication(scanBasePackages = 'com.mbr')
class McpServerApp {

    static void main(String[] args) {
        SpringApplication.run(McpServerApp, args)
    }

    @Bean
    ToolCallbackProvider harAnalysisTools(HarAnalysisService harAnalysisService) {
        MethodToolCallbackProvider.builder()
            .toolObjects(harAnalysisService)
            .build()
    }
}
