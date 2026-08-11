package com.haozgpt.boot;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = "com.haozgpt")
public class HaozGptApplication {

    /**
     * 启动 HaozGPT 后端应用。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        SpringApplication.run(HaozGptApplication.class, args);
    }
}
