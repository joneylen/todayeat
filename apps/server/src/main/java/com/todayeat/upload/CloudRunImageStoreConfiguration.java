package com.todayeat.upload;

import com.todayeat.account.SessionProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("'${todayeat.object.cloud-env:}' != '' and '${todayeat.object.bucket:}' != ''")
class CloudRunImageStoreConfiguration {
    @Bean
    CloudRunStorageClient cloudRunStorageClient(JsonMapper json, SessionProperties session,
                                                @Value("${todayeat.object.cloud-env}") String cloudEnv) {
        return new CloudRunStorageClient(json, session, cloudEnv);
    }

    @Bean
    CloudRunImageStore cloudRunImageStore(CloudRunStorageClient client,
                                          @Value("${todayeat.object.bucket}") String bucket) {
        return new CloudRunImageStore(client, bucket);
    }
}
