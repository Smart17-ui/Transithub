package com.transithub.operations.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.transithub.identity.Authorization;
import com.transithub.identity.Permission;
import com.transithub.identity.Role;
import com.transithub.identity.StaffDirectory;
import com.transithub.shared.audit.AuditRecorder;
import com.transithub.shared.storage.FileStorage;
import com.transithub.shared.storage.FileType;

/**
 * A photo of each crew member, a driver or a conductor (Release 4 step 3). Anyone in the company
 * who sees trips sees the photos; whoever manages trips ({@code trip.manage}) changes them. The
 * image is checked by its first bytes (JPEG or PNG only) and kept in the encrypted file store.
 */
@Service
@Transactional
class CrewPhotoService {

    static final int MAX_BYTES = 2 * 1024 * 1024;

    record Photo(byte[] content, String mediaType) {
    }

    /** Who has a photo, and when it last changed (the app uses it to refresh its copy). */
    record PhotoStamp(UUID personId, Instant updatedAt) {
    }

    private final JdbcClient jdbc;
    private final Authorization authorization;
    private final StaffDirectory staff;
    private final FileStorage storage;
    private final AuditRecorder audit;
    private final Clock clock;

    CrewPhotoService(JdbcClient jdbc, Authorization authorization, StaffDirectory staff, FileStorage storage,
                     AuditRecorder audit, Clock clock) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.staff = staff;
        this.storage = storage;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    List<PhotoStamp> photos() {
        authorization.requireInCompany(Permission.NETWORK_VIEW);
        return jdbc.sql("SELECT person_id, updated_at FROM crew_photo ORDER BY person_id")
                .query((rs, n) -> new PhotoStamp(rs.getObject("person_id", UUID.class),
                        rs.getTimestamp("updated_at").toInstant()))
                .list();
    }

    @Transactional(readOnly = true)
    Optional<Photo> photo(UUID personId) {
        authorization.requireInCompany(Permission.NETWORK_VIEW);
        return jdbc.sql("SELECT storage_key, media_type FROM crew_photo WHERE person_id = ?")
                .param(personId)
                .query((rs, n) -> new Photo(storage.read(rs.getString("storage_key")), rs.getString("media_type")))
                .optional();
    }

    PhotoStamp setPhoto(UUID personId, byte[] content) {
        UUID companyId = authorization.requireInCompany(Permission.TRIP_MANAGE);
        requireCrewMember(companyId, personId);
        if (content.length == 0 || content.length > MAX_BYTES) {
            throw new NetworkService.NetworkRuleException("Choose a photo of at most 2 MB.");
        }
        FileType type = FileType.detect(content).filter(t -> t != FileType.PDF)
                .orElseThrow(() -> new NetworkService.NetworkRuleException("A photo must be a JPEG or PNG picture."));
        String key = storage.store(content);
        Instant now = clock.instant();
        jdbc.sql("""
                INSERT INTO crew_photo (company_id, person_id, storage_key, media_type, updated_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (company_id, person_id)
                DO UPDATE SET storage_key = EXCLUDED.storage_key, media_type = EXCLUDED.media_type, updated_at = EXCLUDED.updated_at
                """)
                .params(companyId, personId, key, type.mediaType(), Timestamp.from(now))
                .update();
        audit.record("crew.photo-changed", "CrewPhoto", personId, companyId, null, null);
        return new PhotoStamp(personId, now);
    }

    void removePhoto(UUID personId) {
        UUID companyId = authorization.requireInCompany(Permission.TRIP_MANAGE);
        if (jdbc.sql("DELETE FROM crew_photo WHERE person_id = ?").param(personId).update() > 0) {
            audit.record("crew.photo-removed", "CrewPhoto", personId, companyId, null, null);
        }
    }

    /** One of the company's drivers (row-level security hides other companies'), or one of its conductors. */
    private void requireCrewMember(UUID companyId, UUID personId) {
        boolean driver = jdbc.sql("SELECT count(*) FROM driver WHERE id = ?").param(personId).query(Long.class).single() > 0;
        if (!driver && staff.companyMemberWithRole(personId, companyId, Role.CONDUCTOR).isEmpty()) {
            throw new NetworkService.NetworkRuleException("This person is not one of your drivers or conductors.");
        }
    }
}
