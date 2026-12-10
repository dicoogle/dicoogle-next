package org.dicoogle.deid.ocr;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Registers the OCR de-identification plugin when {@code app.deid.ocr.enabled=true}. */
@Configuration
@EnableConfigurationProperties(DeidOcrProperties.class)
@ConditionalOnProperty(prefix = "app.deid.ocr", name = "enabled", havingValue = "true")
public class DeidOcrConfig {

  @Bean(initMethod = "start", destroyMethod = "stop")
  DeidOcrPlugin deidOcrPlugin(DeidOcrProperties properties) {
    return new DeidOcrPlugin(properties);
  }
}
