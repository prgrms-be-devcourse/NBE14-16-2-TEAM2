package com.hedge.browser.permission;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.PropertySource;

@Configuration
@PropertySource(value = "classpath:hedge-site-policy.properties", encoding = "UTF-8")
@EnableConfigurationProperties(SitePolicyProperties.class)
class SitePolicyConfig {
}
