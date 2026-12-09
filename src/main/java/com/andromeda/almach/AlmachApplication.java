package com.andromeda.almach;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class AlmachApplication {
    public static void main(String[] args) {
        SpringApplication.run(AlmachApplication.class, args);
    }
}
