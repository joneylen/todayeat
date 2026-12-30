package com.todayeat.integration;

import com.todayeat.upload.FilesystemImageStore;
import com.todayeat.upload.ImageStore;
import java.io.IOException;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("local-session")
@ConditionalOnProperty(name = "todayeat.local.image.directory")
class LocalImageStoreConfiguration {
    @Bean
    ImageStore localImageStore(@Value("${todayeat.local.image.directory}") Path directory) throws IOException {
        return new FilesystemImageStore(directory);
    }
}
