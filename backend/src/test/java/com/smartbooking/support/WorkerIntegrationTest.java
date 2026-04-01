package com.smartbooking.support;

import com.smartbooking.TestcontainersConfiguration;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Base class for tests of the worker process ({@code APP_RUNTIME_ROLE=WORKER}) against the same
 * PostgreSQL and Redis containers as the API tests, plus ElasticMQ configured exactly like Compose
 * (queue, dead-letter queue, max receive count 5) and Mailpit as the SMTP server. Failed messages
 * are redelivered immediately (retry delay 0) so retry and dead-letter paths run in seconds.
 *
 * <p>The worker is started without any JWT key material, as in Compose and AWS, so a worker bean
 * that needed one would fail every test here. Scheduling is off: tests run each job explicitly,
 * so no background job races an assertion.
 */
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.runtime.role=WORKER",
        "app.security.jwt.allow-ephemeral-key=false",
        "app.security.jwt.signing-key=",
        "app.worker.scheduling-enabled=false",
        "app.messaging.region=us-east-1",
        "app.notifications.receive-wait=PT1S",
        "app.notifications.retry-backoff-initial=PT0S"})
public abstract class WorkerIntegrationTest {

    public static final String ELASTICMQ_IMAGE = "softwaremill/elasticmq-native:1.7.1";
    public static final String MAILPIT_IMAGE = "axllent/mailpit:v1.32.0";
    protected static final String QUEUE = "smart-booking-notifications";
    protected static final String DEAD_LETTER_QUEUE = "smart-booking-notifications-dlq";

    private static final GenericContainer<?> ELASTICMQ = new GenericContainer<>(DockerImageName.parse(ELASTICMQ_IMAGE))
            .withCopyFileToContainer(MountableFile.forHostPath("../infra/local-aws/elasticmq.conf"), "/opt/elasticmq.conf")
            .withExposedPorts(9324)
            .waitingFor(Wait.forListeningPort());

    private static final GenericContainer<?> MAILPIT = new GenericContainer<>(DockerImageName.parse(MAILPIT_IMAGE))
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/readyz").forPort(8025));

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    static {
        ELASTICMQ.start();
        MAILPIT.start();
        // The SDK's default credentials chain reads these; ElasticMQ ignores the values.
        System.setProperty("aws.accessKeyId", "test");
        System.setProperty("aws.secretAccessKey", "test");
    }

    @DynamicPropertySource
    static void messaging(DynamicPropertyRegistry registry) {
        registry.add("app.messaging.sqs-endpoint", WorkerIntegrationTest::sqsEndpoint);
        registry.add("app.notifications.smtp.host", MAILPIT::getHost);
        registry.add("app.notifications.smtp.port", () -> MAILPIT.getMappedPort(1025));
    }

    /** An email as Mailpit stored it. */
    protected record Mail(String id, String subject, String text) {
    }

    /** Emails Mailpit received for this address, newest first. */
    protected List<Mail> mailTo(String address) {
        try {
            String query = URLEncoder.encode("to:\"" + address + "\"", StandardCharsets.UTF_8);
            JsonNode search = json.readTree(mailpit("/api/v1/search?query=" + query));
            List<Mail> mails = new ArrayList<>();
            for (JsonNode summary : search.get("messages")) {
                String id = summary.get("ID").asString();
                JsonNode message = json.readTree(mailpit("/api/v1/message/" + id));
                mails.add(new Mail(id, message.get("Subject").asString(), message.get("Text").asString()));
            }
            return mails;
        } catch (Exception e) {
            throw new IllegalStateException("Mailpit query failed", e);
        }
    }

    private static String mailpit(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                URI.create("http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025) + path)).GET().build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString()).body();
    }

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @Autowired
    protected JsonMapper json;

    /** A user row created directly in the database (the worker has no registration API). */
    protected UUID insertUser(String email, boolean verified) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO users (id, email, display_name, password_hash, role, email_verified_at, created_at, updated_at)
                VALUES (?, ?, 'Ana Tester', '{noop}unused', 'CUSTOMER', CASE WHEN ? THEN now() END, now(), now())
                """, id, email, verified);
        return id;
    }

    /** A resource open 00:00–24:00 every day in UTC (15-minute grid, 365-day horizon), as in the API tests. */
    protected UUID openResource() {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO resources (id, name, resource_type, location, capacity, timezone, min_booking_minutes,
                                       booking_horizon_days, cancellation_cutoff_minutes, created_at, updated_at)
                VALUES (?, ?, 'MEETING_ROOM', 'Test floor', 4, 'Etc/UTC', 15, 365, 0, now(), now())
                """, id, "Worker test room " + id);
        jdbcTemplate.update("""
                INSERT INTO resource_operating_hours (resource_id, day_of_week, opens_minute, closes_minute)
                SELECT ?, d, 0, 1440 FROM generate_series(1, 7) AS d
                """, id);
        return id;
    }

    protected static String uniqueEmail() {
        return "worker-" + UUID.randomUUID() + "@example.test";
    }

    protected static String sqsEndpoint() {
        return "http://" + ELASTICMQ.getHost() + ":" + ELASTICMQ.getMappedPort(9324);
    }

    /** A separate client for the test's own view of the queues. */
    protected static SqsClient testSqs() {
        return SqsClient.builder()
                .endpointOverride(URI.create(sqsEndpoint()))
                .region(Region.US_EAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
                .build();
    }

    protected static String queueUrl(SqsClient sqs, String name) {
        return sqs.getQueueUrl(r -> r.queueName(name)).queueUrl();
    }

    /**
     * Receives (and deletes) messages until {@code wanted} of them match, or the timeout passes.
     * Messages from other tests sharing the queue are deleted and ignored.
     */
    protected static List<Message> receiveMatching(SqsClient sqs, String queueName, Predicate<Message> match,
            int wanted, Duration timeout) {
        String url = queueUrl(sqs, queueName);
        List<Message> found = new ArrayList<>();
        Instant deadline = Instant.now().plus(timeout);
        while (found.size() < wanted && Instant.now().isBefore(deadline)) {
            List<Message> batch = sqs.receiveMessage(r -> r.queueUrl(url).maxNumberOfMessages(10).waitTimeSeconds(1)
                    .messageAttributeNames("All").messageSystemAttributeNames(MessageSystemAttributeName.ALL))
                    .messages();
            for (Message message : batch) {
                sqs.deleteMessage(r -> r.queueUrl(url).receiptHandle(message.receiptHandle()));
                if (match.test(message)) {
                    found.add(message);
                }
            }
        }
        return found;
    }
}
