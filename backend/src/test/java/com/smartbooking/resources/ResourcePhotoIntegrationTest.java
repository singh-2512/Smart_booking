package com.smartbooking.resources;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.support.IntegrationTest;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * Resource photographs (RES-12) against S3Mock, the same emulator as Compose (D-03): upload,
 * replacement, removal, validation, size limit, authorization, audit, cache invalidation and
 * object clean-up.
 */
class ResourcePhotoIntegrationTest extends IntegrationTest {

    private static final String BUCKET = "smart-booking-assets";
    private static final GenericContainer<?> S3MOCK = new GenericContainer<>(DockerImageName.parse("adobe/s3mock:5.2.3"))
            .withEnv("COM_ADOBE_TESTING_S3MOCK_STORE_INITIAL_BUCKETS", BUCKET)
            .withExposedPorts(9090)
            .waitingFor(Wait.forListeningPort());

    /** A PNG signature plus filler: the server checks the signature, not the pixels. */
    private static final byte[] PNG = png(2_000);
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10, 'J', 'F', 'I', 'F'};

    static {
        S3MOCK.start();
        System.setProperty("aws.accessKeyId", "test");
        System.setProperty("aws.secretAccessKey", "test");
    }

    @DynamicPropertySource
    static void s3(DynamicPropertyRegistry registry) {
        registry.add("app.media.s3-endpoint", ResourcePhotoIntegrationTest::s3Endpoint);
        registry.add("app.media.bucket", () -> BUCKET);
    }

    private static String s3Endpoint() {
        return "http://" + S3MOCK.getHost() + ":" + S3MOCK.getMappedPort(9090);
    }

    private static byte[] png(int size) {
        byte[] content = new byte[size];
        byte[] signature = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};
        System.arraycopy(signature, 0, content, 0, signature.length);
        return content;
    }

    private URI photoUri(UUID resource) {
        return URI.create("http://localhost:" + port + "/api/v1/admin/resources/" + resource + "/photo");
    }

    private HttpResponse<String> upload(UUID resource, String contentType, byte[] content, String token)
            throws Exception {
        return http.send(HttpRequest.newBuilder(photoUri(resource))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", contentType)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(content)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> delete(UUID resource, String token) throws Exception {
        return http.send(HttpRequest.newBuilder(photoUri(resource)).header("Authorization", "Bearer " + token)
                .DELETE().build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Reads an object straight from S3Mock (path style), as the edge does for /media/*. */
    private HttpResponse<byte[]> object(String photoUrl) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(s3Endpoint() + "/" + BUCKET + photoUrl)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    private int auditRows(UUID resource, String action) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM audit_events WHERE entity_id = ? AND action = ?", Integer.class, resource, action);
        return n == null ? 0 : n;
    }

    @Test
    void uploadReplaceAndRemoveAPhotograph() throws Exception {
        String admin = admin().token();
        UUID resource = openResource(0);

        long version = body(get("/api/v1/admin/resources/" + resource, admin)).get("version").asLong();
        HttpResponse<String> first = upload(resource, "image/png", PNG, admin);
        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(body(first).get("version").asLong()).as("an open edit form stays valid").isEqualTo(version);
        String firstUrl = body(first).get("photoUrl").asString();
        assertThat(firstUrl).matches("/media/resources/" + resource + "/[0-9a-f-]{36}\\.png");
        HttpResponse<byte[]> stored = object(firstUrl);
        assertThat(stored.statusCode()).isEqualTo(200);
        assertThat(Arrays.equals(stored.body(), PNG)).isTrue();
        assertThat(stored.headers().firstValue("Content-Type")).hasValueSatisfying(t -> assertThat(t).startsWith("image/png"));

        // Public reads show it: the catalogue cache was invalidated after the commit.
        String customer = verifiedUser().token();
        assertThat(body(get("/api/v1/resources/" + resource, customer)).get("photoUrl").asString()).isEqualTo(firstUrl);

        String secondUrl = body(upload(resource, "image/jpeg", JPEG, admin)).get("photoUrl").asString();
        assertThat(secondUrl).endsWith(".jpg").isNotEqualTo(firstUrl);
        assertThat(object(firstUrl).statusCode()).as("replaced object deleted").isEqualTo(404);
        assertThat(body(get("/api/v1/resources/" + resource, customer)).get("photoUrl").asString()).isEqualTo(secondUrl);

        HttpResponse<String> removed = delete(resource, admin);
        assertThat(removed.statusCode()).isEqualTo(200);
        assertThat(body(removed).get("photoUrl").isNull()).isTrue();
        assertThat(object(secondUrl).statusCode()).isEqualTo(404);
        assertThat(body(get("/api/v1/resources/" + resource, customer)).get("photoUrl").isNull()).isTrue();

        assertThat(auditRows(resource, "RESOURCE_PHOTO_CHANGED")).isEqualTo(2);
        assertThat(auditRows(resource, "RESOURCE_PHOTO_REMOVED")).isEqualTo(1);
    }

    /** Concurrent uploads are serialised by the row lock: each deletes exactly what it replaced. */
    @Test
    void concurrentUploadsLeaveExactlyOneObject() throws Exception {
        String admin = admin().token();
        UUID resource = openResource(0);

        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            List<java.util.concurrent.Future<HttpResponse<String>>> uploads = new java.util.ArrayList<>();
            for (int i = 0; i < 8; i++) {
                uploads.add(executor.submit(() -> upload(resource, "image/png", PNG, admin)));
            }
            for (var upload : uploads) {
                assertThat(upload.get().statusCode()).isEqualTo(200);
            }
        }

        String current = body(get("/api/v1/admin/resources/" + resource, admin)).get("photoUrl").asString();
        assertThat(storedKeys(resource)).containsExactly(current.substring(1));
        assertThat(auditRows(resource, "RESOURCE_PHOTO_CHANGED")).isEqualTo(8);
    }

    private List<String> storedKeys(UUID resource) throws Exception {
        String xml = http.send(HttpRequest.newBuilder(URI.create(s3Endpoint() + "/" + BUCKET
                + "?list-type=2&prefix=media/resources/" + resource + "/")).GET().build(),
                HttpResponse.BodyHandlers.ofString()).body();
        return java.util.regex.Pattern.compile("<Key>([^<]+)</Key>").matcher(xml).results()
                .map(m -> m.group(1)).toList();
    }

    @Test
    void contentMustBeAnAcceptedImageMatchingItsDeclaredType() throws Exception {
        String admin = admin().token();
        UUID resource = openResource(0);

        HttpResponse<String> mislabelled = upload(resource, "image/jpeg", PNG, admin);
        assertThat(mislabelled.statusCode()).isEqualTo(400);
        assertThat(body(mislabelled).get("type").asString()).isEqualTo("/problems/photo-invalid");

        byte[] html = "<html><script>alert(1)</script>".getBytes(StandardCharsets.UTF_8);
        assertThat(upload(resource, "image/png", html, admin).statusCode()).isEqualTo(400);

        byte[] svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes(StandardCharsets.UTF_8);
        assertThat(upload(resource, "image/svg+xml", svg, admin).statusCode()).isEqualTo(415);

        assertThat(auditRows(resource, "RESOURCE_PHOTO_CHANGED")).isZero();
        assertThat(body(get("/api/v1/admin/resources/" + resource, admin)).get("photoUrl").isNull()).isTrue();
    }

    @Test
    void photosOverTheLimitAreRejectedAndOneAtTheLimitIsAccepted() throws Exception {
        String admin = admin().token();

        assertThat(upload(openResource(0), "image/png", png(2 * 1024 * 1024 + 1), admin).statusCode()).isEqualTo(413);
        assertThat(upload(openResource(0), "image/png", png(2 * 1024 * 1024), admin).statusCode()).isEqualTo(200);
    }

    @Test
    void onlyAdministratorsMayChangePhotos() throws Exception {
        UUID resource = openResource(0);
        String customer = verifiedUser().token();

        assertThat(upload(resource, "image/png", PNG, customer).statusCode()).isEqualTo(403);
        assertThat(delete(resource, customer).statusCode()).isEqualTo(403);
    }

    @Test
    void unknownResourceIsNotFound() throws Exception {
        assertThat(upload(UUID.randomUUID(), "image/png", PNG, admin().token()).statusCode()).isEqualTo(404);
    }
}
