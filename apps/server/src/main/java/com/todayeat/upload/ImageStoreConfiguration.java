package com.todayeat.upload;

import java.io.IOException;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("'${todayeat.object.cloud-env:}' == '' and '${todayeat.image.directory:}' != ''")
class ImageStoreConfiguration {
    @Bean
    ImageStore imageStore(@Value("${todayeat.image.directory}") Path directory) throws IOException {
        return new FilesystemImageStore(directory);
    }
}
