package com.alergoassist.patient;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class PatientServiceApplication {

    public static void main(String[] args) {
        // QA delivery verification marker (no runtime behavior change).
        SpringApplication.run(PatientServiceApplication.class, args);
    }
}
