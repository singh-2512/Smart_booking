package com.smartbooking.media;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * Writes and deletes immutable media objects. Keys are never reused (each upload gets a new
 * random name), so the edge may cache them for a year and a replaced photo can never be served
 * stale from a cache.
 */
public class MediaStore {

    private static final Logger log = LoggerFactory.getLogger(MediaStore.class);

    private final S3Client s3;
    private final String bucket;

    public MediaStore(S3Client s3, String bucket) {
        this.s3 = s3;
        this.bucket = bucket;
    }

    public void put(String key, byte[] content, String contentType) {
        s3.putObject(b -> b.bucket(bucket).key(key).contentType(contentType)
                .cacheControl("public, max-age=31536000, immutable"), RequestBody.fromBytes(content));
    }

    /**
     * Best effort: called after the database no longer references the object (or never did). A
     * failure leaves an unreferenced object behind — wasted bytes, never a broken page — so it is
     * logged rather than failing a change that has already committed.
     */
    public void deleteQuietly(String key) {
        try {
            s3.deleteObject(b -> b.bucket(bucket).key(key));
        } catch (RuntimeException e) {
            log.warn("Could not delete media object {}; it is no longer referenced", key, e);
        }
    }
}
