package com.cupk.research;

import com.cupk.aiacademy.model.RuntimeModelProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(scanBasePackages = "com.cupk.research", excludeName = {
        "com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration",
        "org.springframework.boot.autoconfigure.neo4j.Neo4jAutoConfiguration",
        "org.springframework.ai.autoconfigure.openai.OpenAiAutoConfiguration"
})
@EnableConfigurationProperties(RuntimeModelProperties.class)
@EnableScheduling
public class ResearchApplication {
    public static void main(String[] args) {
        var application = new SpringApplication(ResearchApplication.class);
        application.setDefaultProperties(java.util.Map.of("spring.config.name", "application-research"));
        application.run(args);
    }
}
