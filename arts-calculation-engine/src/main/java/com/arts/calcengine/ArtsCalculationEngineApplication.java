package com.arts.calcengine;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class ArtsCalculationEngineApplication {
    public static void main(String[] args) {
        SpringApplication.run(ArtsCalculationEngineApplication.class, args);
    }
}
