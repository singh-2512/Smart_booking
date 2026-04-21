package com.smartbooking.resources;

import com.smartbooking.audit.AuditAction;
import com.smartbooking.audit.AuditLog;
import com.smartbooking.config.ApiProcess;
import com.smartbooking.media.MediaStore;
import com.smartbooking.resources.ResourceDtos.ResourceDetail;
import com.smartbooking.resources.ResourceService.ResourceChanged;
import com.smartbooking.web.ApiException;
import com.smartbooking.web.ProblemType;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The optional resource photograph (RES-12). Object storage and the database cannot commit
 * together, so the order is chosen to make every failure harmless:
 *
 * <ol>
 *   <li>upload the new object under a fresh random key (nothing references it yet);
 *   <li>in one transaction, lock the resource row, point it at the new key, write the audit row
 *       and publish the cache-invalidation event;
 *   <li>after the commit, delete the previous object; after a rollback, delete the new one.
 * </ol>
 *
 * A crash between steps leaves at most an unreferenced object, never a reference to a missing one.
 *
 * <p>The row lock ({@code FOR UPDATE}) serialises concurrent photo changes, so each one deletes
 * exactly the object it replaced. The photo is written with SQL rather than through the entity on
 * purpose: it must not bump the resource's {@code version}, or an administrator who uploads a
 * photo while editing the details would get a {@code resource-modified} conflict on save.
 */
@Service
@ApiProcess
public class ResourcePhotoService {

    private final ResourceRepository resources;
    private final MediaStore media;
    private final AuditLog audit;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    public ResourcePhotoService(ResourceRepository resources, MediaStore media, AuditLog audit, JdbcTemplate jdbc,
            TransactionTemplate transactions, ApplicationEventPublisher events, Clock clock) {
        this.resources = resources;
        this.media = media;
        this.audit = audit;
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.events = events;
        this.clock = clock;
    }

    public ResourceDetail replace(UUID adminId, UUID resourceId, MediaType declared, byte[] content) {
        PhotoFormat format = PhotoFormat.detect(content)
                .filter(f -> f.contentType().equals(declared.getType() + "/" + declared.getSubtype()))
                .orElseThrow(() -> new ApiException(ProblemType.PHOTO_INVALID,
                        "The file is not a JPEG, PNG or WebP image matching its declared type."));
        if (!resources.existsById(resourceId)) {
            throw new ApiException(ProblemType.NOT_FOUND, "Resource not found.");
        }
        String key = "media/resources/" + resourceId + "/" + UUID.randomUUID() + "." + format.extension();
        media.put(key, content, format.contentType());

        Change change;
        try {
            change = transactions.execute(status -> {
                String previous = lockPhotoKey(resourceId);
                setPhotoKey(resourceId, key);
                audit.record(adminId, AuditAction.RESOURCE_PHOTO_CHANGED, "resource", resourceId,
                        Map.of("contentType", format.contentType(), "bytes", content.length));
                events.publishEvent(new ResourceChanged(resourceId));
                return new Change(previous, detail(resourceId));
            });
        } catch (RuntimeException e) {
            media.deleteQuietly(key);
            throw e;
        }
        if (change.previousKey() != null) {
            media.deleteQuietly(change.previousKey());
        }
        return change.detail();
    }

    public ResourceDetail remove(UUID adminId, UUID resourceId) {
        Change change = transactions.execute(status -> {
            String previous = lockPhotoKey(resourceId);
            if (previous != null) {
                setPhotoKey(resourceId, null);
                audit.record(adminId, AuditAction.RESOURCE_PHOTO_REMOVED, "resource", resourceId, Map.of());
                events.publishEvent(new ResourceChanged(resourceId));
            }
            return new Change(previous, detail(resourceId));
        });
        if (change.previousKey() != null) {
            media.deleteQuietly(change.previousKey());
        }
        return change.detail();
    }

    private record Change(String previousKey, ResourceDetail detail) {
    }

    /** The current key under a row lock; 404 if the resource does not exist. */
    private String lockPhotoKey(UUID resourceId) {
        List<String> keys = jdbc.query("SELECT photo_key FROM resources WHERE id = ? FOR UPDATE",
                (rs, row) -> rs.getString(1), resourceId);
        if (keys.isEmpty()) {
            throw new ApiException(ProblemType.NOT_FOUND, "Resource not found.");
        }
        return keys.getFirst();
    }

    private void setPhotoKey(UUID resourceId, String key) {
        jdbc.update("UPDATE resources SET photo_key = ?, updated_at = ? WHERE id = ?", key,
                Timestamp.from(clock.instant()), resourceId);
    }

    private ResourceDetail detail(UUID resourceId) {
        return resources.findWithHoursById(resourceId).map(ResourceDetail::from)
                .orElseThrow(() -> new ApiException(ProblemType.NOT_FOUND, "Resource not found."));
    }
}
