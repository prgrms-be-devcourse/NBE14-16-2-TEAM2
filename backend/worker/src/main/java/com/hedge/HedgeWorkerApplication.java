package com.hedge;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

// com.hedge에 두어 common, agent-core의 코드도 함께 등록
@SpringBootApplication
public class HedgeWorkerApplication {

    public static void main(String[] args) {
        SpringApplication.run(HedgeWorkerApplication.class, args);
    }
}
