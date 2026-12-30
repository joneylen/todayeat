package com.todayeat;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
@ConfigurationPropertiesScan
public class TodayeatApplication {
    public static void main(String[] args) {
        if (args.length > 0 && ("migrate".equals(args[0]) || "seed".equals(args[0]) || "seed-gallery".equals(args[0]))) {
            com.todayeat.database.DatabaseCommand.run(args);
            return;
        }
        SpringApplication.run(TodayeatApplication.class, args);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
