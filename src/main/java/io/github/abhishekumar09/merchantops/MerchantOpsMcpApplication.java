package io.github.abhishekumar09.merchantops;

import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class MerchantOpsMcpApplication {

    public static void main(String[] args) {
        SpringApplication.run(MerchantOpsMcpApplication.class, args);
    }

    /** Exposes every @Tool method of MerchantOpsTools as an MCP tool. */
    @Bean
    ToolCallbackProvider merchantOpsToolCallbacks(MerchantOpsTools tools) {
        return MethodToolCallbackProvider.builder().toolObjects(tools).build();
    }
}
