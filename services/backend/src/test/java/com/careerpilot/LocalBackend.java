package com.careerpilot;

import com.careerpilot.database.TestDatabase;
import org.springframework.boot.SpringApplication;

/**
 * The backend with a temporary database, for a computer without a Supabase project.
 * Everything you save is gone when you stop it.
 *
 * <p>Run it in services/backend: {@code mvn spring-boot:test-run@local}
 */
public class LocalBackend {

    public static void main(String[] args) {
        SpringApplication application = new SpringApplication(BackendApplication.class);
        application.addInitializers(new TestDatabase());
        application.run(args);
    }
}
