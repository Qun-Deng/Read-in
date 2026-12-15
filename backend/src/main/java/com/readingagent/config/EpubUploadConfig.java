package com.readingagent.config;

import jakarta.servlet.MultipartConfigElement;
import org.springframework.boot.autoconfigure.web.servlet.MultipartProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.unit.DataSize;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MultipartProperties.class)
public class EpubUploadConfig {
    private final long maxBytes;

    public EpubUploadConfig(MultipartProperties properties) {
        maxBytes = properties.getMaxFileSize().toBytes();
        if (maxBytes <= 0) throw new IllegalArgumentException("EPUB_MAX_MB must be positive");
    }

    public long maxBytes() {
        return maxBytes;
    }

    @Bean
    MultipartConfigElement multipartConfigElement(MultipartProperties properties) {
        // Allow multipart headers without increasing the limit of an individual book.
        properties.setMaxRequestSize(DataSize.ofBytes(Math.addExact(maxBytes, 1024 * 1024)));
        return properties.createMultipartConfig();
    }
}
