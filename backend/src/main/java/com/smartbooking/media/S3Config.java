package com.smartbooking.media;

import com.smartbooking.config.ApiProcess;
import com.smartbooking.messaging.MessagingProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;

/**
 * S3 client for the API (photo uploads). Only the API writes media, so only the API task role has
 * {@code s3:PutObject}/{@code DeleteObject}, and only on {@code media/resources/*} (SEC-11).
 * Path-style addressing is needed for S3Mock, which cannot resolve bucket subdomains.
 */
@Configuration
@ApiProcess
@EnableConfigurationProperties({MediaProperties.class, MessagingProperties.class})
public class S3Config {

    @Bean(destroyMethod = "close")
    S3Client s3Client(MediaProperties media, MessagingProperties messaging) {
        S3ClientBuilder builder = S3Client.builder().credentialsProvider(DefaultCredentialsProvider.builder().build());
        if (StringUtils.hasText(messaging.region())) {
            builder.region(Region.of(messaging.region()));
        }
        if (media.s3Endpoint() != null) {
            builder.endpointOverride(media.s3Endpoint()).forcePathStyle(true);
        }
        return builder.build();
    }

    @Bean
    MediaStore mediaStore(S3Client s3, MediaProperties media) {
        return new MediaStore(s3, media.bucket());
    }
}
