package com.securepay;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class SecurepayApplication {

	public static void main(String[] args) {
		if (args.length > 0 && java.util.Set.of("migrate", "provision-admin").contains(args[0])) {
            if (args.length != 1) { System.err.println("Management commands accept input on stdin only"); System.exit(1); return; }
            System.exit(com.securepay.service.ManagementCommands.run(args[0], System.getenv(), System.in));
            return;
        }
        SpringApplication.run(SecurepayApplication.class, args);
	}

}
