package com.alergoassist.identity;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class IdentityServiceApplication {

	public static void main(String[] args) {
		// QA delivery verification marker (no runtime behavior change).
		SpringApplication.run(IdentityServiceApplication.class, args);
	}

}
