package com.smartbooking.media;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * Photograph storage under {@code app.media} (RES-12, D-03).
 *
 * @param bucket S3 bucket holding {@code media/…} objects (S3Mock's initial bucket locally)
 * @param s3Endpoint endpoint override for S3Mock; empty in AWS
 * @param maxPhotoSize largest accepted upload; also the request-body limit of the upload endpoint
 */
@Validated
@ConfigurationProperties(prefix = "app.media")
public record MediaProperties(
        @NotBlank String bucket,
        URI s3Endpoint,
        @NotNull DataSize maxPhotoSize) {
}
